package org.atlasalign.application.manual;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.atlasalign.core.Point2D;

/**
 * Deterministic manual exterior-border solver. It replaces only one side's
 * outer-border group and reuses the shared, locally supported warp field.
 */
public final class BoundaryWarpSolver {

    public static final String SOLVER_REVISION =
            "manual-outer-border-compact-pwa-v9-conforming-border";
    public static final String GROUP_ID = "outer-boundary";
    public static final int MINIMUM_INCLUDED_MATCHES = 4;
    public static final int MAXIMUM_MATCHES = 48;
    public static final int DEFAULT_SUGGESTED_MATCHES = 24;
    public static final double MINIMUM_SAFE_STEP_FRACTION = 1.0 / 1024.0;
    private static final int SAFE_STEP_BISECTION_ITERATIONS = 16;

    private static void checkCancelled(final java.util.function.BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Border operation cancelled");
    }

    /** Suggests editable local pairs from the current coarse placement. */
    public BoundaryWarpRequest suggest(final BoundaryWarpRequest request) {
        return suggest(request, DEFAULT_SUGGESTED_MATCHES);
    }

    /** Suggests the requested deterministic density without solving it. */
    public BoundaryWarpRequest suggest(
            final BoundaryWarpRequest request,
            final int requestedCount) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(
                request, "request");
        requireBoundarySamples(checked);
        if (requestedCount < MINIMUM_INCLUDED_MATCHES
                || requestedCount > MAXIMUM_MATCHES) {
            throw new IllegalArgumentException(
                    "Boundary density must be from 4 to 48");
        }
        final double diagonal = Math.hypot(
                checked.previewWidth(), checked.previewHeight());
        final List<BoundaryFitSample> uniqueTissue = uniqueSamples(
                checked.tissueBoundary());
        final List<ManualWarpControl> installedBorder = checked.priorControls().stream()
                .filter(control -> control.atlasSide() == checked.targetSide()
                        && control.groupId().equals(GROUP_ID)).toList();
        final int minimumCoverage = minimumCoverageCount(checked.exteriorArcs());
        final int actualCount = Math.max(Math.min(requestedCount, uniqueTissue.size()), minimumCoverage);
        if (actualCount > MAXIMUM_MATCHES) {
            throw new ManualWarpException(ManualWarpFailureKind.CONTROL_LIMIT,
                    "This atlas side has too many separate exterior arcs to cover within 48 Border points.",
                    "Exterior arc coverage requires " + actualCount + " points");
        }
        if (uniqueTissue.size() < actualCount) {
            throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                    "The tissue outline cannot support enough distinct targets to cover every atlas exterior arc.",
                    "Requested Border points=" + actualCount
                            + ", distinct tissue samples=" + uniqueTissue.size());
        }
        if (!installedBorder.isEmpty() && actualCount != installedBorder.size()) {
            throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                    "Keep the applied Border density (" + installedBorder.size()
                            + " points), or explicitly clear the warp before choosing a new density.",
                    "Changing installed Border density cannot preserve its exact mesh baseline");
        }
        final List<AssignedBoundarySample> atlasAnchors = installedBorder.isEmpty()
                ? evenlySpacedAcrossArcs(checked.exteriorArcs(), actualCount)
                : installedBorderAnchors(checked, installedBorder);
        if (!installedBorder.isEmpty()) {
            requireEveryArcCovered(checked.exteriorArcs(), atlasAnchors,
                    "The applied Border controls");
        }
        final Point2D centre = centroid(atlasAnchors.stream()
                .map(anchor -> anchor.sample().point()).toList());
        final List<Suggested> proposals = monotonicSuggestions(
                atlasAnchors.stream().map(AssignedBoundarySample::sample).toList(),
                uniqueTissue, diagonal, centre);
        final List<BoundaryFitMatch> matches = new ArrayList<>();
        final Map<String, String> matchArcIds = new java.util.LinkedHashMap<>();
        for (int index = 0; index < proposals.size(); index++) {
            final Suggested value = proposals.get(index);
            final String id = String.format(Locale.ROOT,
                    "border-%s-suggested-%02d",
                    checked.targetSide().name().toLowerCase(Locale.ROOT),
                    index + 1);
            matches.add(new BoundaryFitMatch(id,
                    value.atlas().point(), value.tissue().point(),
                    BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                    true));
            matchArcIds.put(id, atlasAnchors.get(index).arcId());
        }
        final var suggested = checked.withMatchesAndArcAssignments(
                matches, matchArcIds);
        final var released =
                checked.priorWarp()
                        .map(w -> w.constraints().releasedBorderControlIds())
                        .orElse(Set.of());
        return suggested.withMatches(
                suggested.matches().stream()
                        .map(
                                match ->
                                        released.contains(
                                                        suggested
                                                                .baselineFor(match.id())
                                                                .controlId())
                                                ? match.withIncluded(false)
                                                : match)
                        .toList());
    }

    /**
     * Migrates a saved draft onto the complete exterior without replacing authored
     * endpoints or an installed control baseline. A capacity failure leaves the
     * caller's immutable draft untouched.
     */
    public BoundaryWarpRequest refreshCoverage(final BoundaryWarpRequest saved,
            final BoundaryWarpRequest fresh, final Set<String> manuallyEditedTargetIds) {
        if (saved.targetSide() != fresh.targetSide()
                || !saved.precondition().equals(fresh.precondition())) {
            throw new IllegalArgumentException("Border coverage belongs to another placement");
        }
        final boolean topologyChanged = !saved.exteriorArcs().equals(fresh.exteriorArcs());
        if (!topologyChanged && hasCompleteExteriorCoverage(saved)) return saved;
        final Set<String> manual = Set.copyOf(manuallyEditedTargetIds);
        final boolean installed = saved.priorControls().stream().anyMatch(control ->
                control.atlasSide() == saved.targetSide() && control.groupId().equals(GROUP_ID));
        final var matches = new ArrayList<BoundaryFitMatch>();
        final var baselines = new ArrayList<BoundaryWarpBaselinePoint>();
        final var assignments = new java.util.LinkedHashMap<String, String>();
        final var movable = new ArrayList<BoundaryFitMatch>();
        for (final var match : saved.matches()) {
            if (topologyChanged && !installed && match.included() && !manual.contains(match.id())
                    && (match.origin() == BoundaryFitMatchOrigin.AUTO_SUGGESTED
                            || match.origin() == BoundaryFitMatchOrigin.CURRENT_BORDER)) {
                movable.add(match);
            } else {
                matches.add(match);
                final var baseline = saved.baselineFor(match.id());
                baselines.add(baseline);
                assignments.put(match.id(), nearestArc(baseline.targetPoint(), fresh.exteriorArcs()).arc().id());
            }
        }
        // Allocate by physical length, reserving the nearest generated slot for
        // every authored point (including hidden exclusions).
        final int count = Math.max(saved.matches().size(), minimumCoverageCount(fresh.exteriorArcs()));
        final var desired = new ArrayList<>(evenlySpacedAcrossArcs(fresh.exteriorArcs(), count));
        for (final var match : matches) {
            final var baseline = saved.baselineFor(match.id());
            AssignedBoundarySample nearest = null;
            double error = Double.POSITIVE_INFINITY;
            for (final var candidate : desired) {
                if (!candidate.arcId().equals(assignments.get(match.id()))) continue;
                final double d = distance(candidate.sample().point(), baseline.targetPoint());
                if (d < error) { error = d; nearest = candidate; }
            }
            if (nearest != null) desired.remove(nearest);
        }
        for (final var match : movable) {
            if (desired.isEmpty()) {
                matches.add(match);
                baselines.add(saved.baselineFor(match.id()));
                assignments.put(match.id(), nearestArc(saved.baselineFor(match.id()).targetPoint(),
                        fresh.exteriorArcs()).arc().id());
                continue;
            }
            final var anchor = desired.remove(0);
            final var point = anchor.sample().point();
            matches.add(new BoundaryFitMatch(match.id(), point, point,
                    BoundaryFitMatchOrigin.CURRENT_BORDER, true));
            baselines.add(newBaseline(fresh, match.id(), saved.baselineFor(match.id()).controlId(), point));
            assignments.put(match.id(), anchor.arcId());
        }
        // Independently inspect complete arc intervals, including both exposed
        // endpoints. Exclusions count as authored coverage and release adjacent
        // intervals; migration never fills those explicitly released intervals.
        for (final var arc : fresh.exteriorArcs()) {
            final int desiredCount = Math.max(arc.closed() ? 4 : 2,
                    (int) Math.ceil(count * arc.length() / fresh.exteriorArcs().stream()
                            .mapToDouble(BoundaryExteriorArc::length).sum()));
            for (int position = 0; position < desiredCount; position++) {
                final double fraction = arc.closed() ? position / (double) desiredCount
                        : position / (double) (desiredCount - 1);
                final var point = arc.sampleAtFraction(fraction).point();
                final double along = fraction * arc.length();
                final var ordered = matches.stream().filter(m -> assignments.get(m.id()).equals(arc.id()))
                        .sorted(Comparator.comparingDouble(m -> arc.project(
                                baselineById(baselines, m.id()).targetPoint()).distanceAlong())).toList();
                final double spacing = arc.length() / Math.max(1, desiredCount - (arc.closed() ? 0 : 1));
                final boolean endpoint = !arc.closed() && (position == 0 || position == desiredCount - 1);
                final boolean covered = ordered.stream().anyMatch(m -> {
                    double gap = Math.abs(arc.project(baselineById(baselines, m.id()).targetPoint()).distanceAlong() - along);
                    if (arc.closed()) gap = Math.min(gap, arc.length() - gap);
                    return gap <= (endpoint ? 1e-5 : spacing * .6);
                });
                if (covered || releasedInterval(ordered, baselines, arc, along)) continue;
                if (matches.size() >= MAXIMUM_MATCHES) {
                    throw new ManualWarpException(ManualWarpFailureKind.CONTROL_LIMIT,
                            "The saved points leave an exterior gap that needs more than 48 points on this side. The original draft is retained. Release or simplify point edits before updating coverage.",
                            "Missing coverage on exterior arc " + arc.id() + " at " + along);
                }
                String id = "border-" + fresh.targetSide().name().toLowerCase(Locale.ROOT)
                        + "-coverage-" + (matches.size() + 1);
                while (assignments.containsKey(id)) id += "-new";
                matches.add(new BoundaryFitMatch(id, point, point, BoundaryFitMatchOrigin.CURRENT_BORDER, true));
                baselines.add(newBaseline(fresh, id, "outer-boundary-coverage-"
                        + fresh.targetSide().name().toLowerCase(Locale.ROOT) + "-" + id, point));
                assignments.put(id, arc.id());
            }
        }
        // Retain the original list order/identities wherever possible. Added
        // points follow; arc order is explicit and independent of list order.
        final Map<String, Integer> oldOrder = new HashMap<>();
        for (int index = 0; index < saved.matches().size(); index++) oldOrder.put(saved.matches().get(index).id(), index);
        matches.sort(Comparator.comparingInt(m -> oldOrder.getOrDefault(m.id(), Integer.MAX_VALUE)));
        return fresh.withMatchesArcIdsAndBaseline(matches, assignments, baselines);
    }

    public static boolean hasCompleteExteriorCoverage(final BoundaryWarpRequest request) {
        for (final var arc : request.exteriorArcs()) {
            final var ordered = request.matches().stream()
                    .filter(m -> request.matchArcIds().get(m.id()).equals(arc.id()))
                    .sorted(Comparator.comparingDouble(m -> arc.project(request.baselineFor(m.id()).targetPoint()).distanceAlong())).toList();
            if (ordered.size() < (arc.closed() ? 4 : 2)) return false;
            if (!arc.closed()) {
                for (final double endpoint : new double[] {0, arc.length()}) {
                    final boolean represented = ordered.stream().anyMatch(m -> Math.abs(
                            arc.project(request.baselineFor(m.id()).targetPoint()).distanceAlong() - endpoint) < 1e-5);
                    if (!represented && !releasedInterval(ordered, request.baselinePoints(), arc, endpoint)) return false;
                }
            }
        }
        return true;
    }

    private static BoundaryWarpBaselinePoint baselineById(
            final List<BoundaryWarpBaselinePoint> baselines, final String id) {
        return baselines.stream().filter(point -> point.matchId().equals(id)).findFirst().orElseThrow();
    }

    private static BoundaryWarpBaselinePoint newBaseline(final BoundaryWarpRequest request,
            final String matchId, final String controlId, final Point2D target) {
        final Point2D source = request.priorWarp().map(warp -> warp.inverse(request.targetSide(), target)).orElse(target);
        final Point2D reproduced = request.priorWarp().map(warp -> warp.apply(request.targetSide(), source)).orElse(source);
        if (distance(reproduced, target) > 1e-6)
            throw new IllegalArgumentException("The existing warp cannot reproduce a new exterior anchor accurately");
        return new BoundaryWarpBaselinePoint(matchId, controlId, source, target);
    }

    private static boolean releasedInterval(final List<BoundaryFitMatch> ordered,
            final List<BoundaryWarpBaselinePoint> baselines, final BoundaryExteriorArc arc, final double position) {
        if (ordered.isEmpty()) return false;
        BoundaryFitMatch before = null, after = null;
        for (final var match : ordered) {
            final double along = arc.project(baselineById(baselines, match.id()).targetPoint()).distanceAlong();
            if (along <= position) before = match;
            if (along >= position && after == null) after = match;
        }
        if (arc.closed()) {
            if (before == null) before = ordered.get(ordered.size() - 1);
            if (after == null) after = ordered.get(0);
        }
        return (before != null && !before.included()) || (after != null && !after.included());
    }

    /** Snap only untouched included targets, retaining IDs, exclusions and the exact fitting baseline. */
    public BoundaryWarpRequest snapToTissue(final BoundaryWarpRequest request,
            final Set<String> manuallyEditedTargetIds) {
        requireBoundarySamples(request);
        final Set<String> manual = Set.copyOf(manuallyEditedTargetIds);
        final Set<String> known = request.matches().stream()
                .map(BoundaryFitMatch::id)
                .collect(java.util.stream.Collectors.toSet());
        if (!known.containsAll(manual)) {
            throw new IllegalArgumentException(
                    "Unknown manually edited Border target");
        }
        final List<BoundaryFitMatch> included = request.matches().stream()
                .filter(BoundaryFitMatch::included).toList();
        if (included.size() < MINIMUM_INCLUDED_MATCHES) {
            throw new IllegalArgumentException(
                    "Keep at least four well-spaced border points included");
        }
        final Map<String, TissueProjection> projections = new HashMap<>();
        for (final BoundaryFitMatch match : included) {
            if (manual.contains(match.id())) {
                projections.put(match.id(), projectToTissue(
                        match.tissuePreviewPoint(), request.tissueBoundary()));
            }
        }
        final java.util.TreeMap<Double, BoundaryFitSample> candidates =
                new java.util.TreeMap<>();
        for (int index = 0; index < request.tissueBoundary().size(); index++) {
            candidates.put((double) index, request.tissueBoundary().get(index));
        }
        for (final TissueProjection projection : projections.values()) {
            candidates.put(projection.segment() + projection.fraction(),
                    new BoundaryFitSample(projection.point(),
                            request.tissueBoundary().get(projection.segment()).normal()));
        }
        final Set<Point2D> seen = new HashSet<>();
        final List<BoundaryFitSample> tissue = candidates.values().stream()
                .filter(sample -> seen.add(sample.point())).toList();
        if (tissue.size() < included.size()) {
            throw new IllegalArgumentException(
                    "The tissue outline has too few distinct targets");
        }
        final Map<String, Point2D> targets = new HashMap<>();
        final Set<Point2D> occupied = new HashSet<>();
        for (final BoundaryExteriorArc arc : request.exteriorArcs()) {
            final List<BoundaryFitMatch> ordered = request.matches().stream()
                    .filter(match -> match.included()
                            && request.matchArcIds().get(match.id()).equals(arc.id()))
                    .sorted(Comparator.comparingDouble(match -> boundaryPosition(
                            request.baselineFor(match.id()).targetPoint(), arc)))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            if (ordered.isEmpty()) {
                continue;
            }
            // A fixed first edited endpoint makes all author-specified target
            // order constraints participate in every trial on this arc.
            for (int index = 0; index < ordered.size(); index++) {
                if (manual.contains(ordered.get(index).id())) {
                    java.util.Collections.rotate(ordered, -index);
                    break;
                }
            }
            final double[][] scores = new double[ordered.size()][tissue.size()];
            for (int index = 0; index < ordered.size(); index++) {
                final BoundaryFitMatch match = ordered.get(index);
                final Point2D baseline = request.baselineFor(match.id()).targetPoint();
                int fixed = -1;
                if (manual.contains(match.id())) {
                    final Point2D projected = projections.get(match.id()).point();
                    for (int target = 0; target < tissue.size(); target++) {
                        if (tissue.get(target).point().equals(projected)) {
                            fixed = target;
                            break;
                        }
                    }
                    if (fixed < 0) {
                        throw new IllegalStateException(
                                "Manual target projection is missing");
                    }
                }
                for (int target = 0; target < tissue.size(); target++) {
                    final Point2D destination = tissue.get(target).point();
                    scores[index][target] = fixed >= 0
                            ? (target == fixed ? 0 : Double.POSITIVE_INFINITY)
                            : occupied.contains(destination) || !insideAssignedSide(request, destination)
                                    ? Double.POSITIVE_INFINITY
                                    : distance(baseline, destination);
                }
            }
            final List<Integer> starts = new ArrayList<>();
            for (int index = 0; index < tissue.size(); index++) {
                if (Double.isFinite(scores[0][index])) {
                    starts.add(index);
                }
            }
            starts.sort(Comparator.comparingDouble(
                            (Integer index) -> scores[0][index])
                    .thenComparingInt(Integer::intValue));
            MonotonicSelection best = null;
            for (int choice = 0; choice < Math.min(16, starts.size()); choice++) {
                for (final int direction : new int[] {1, -1}) {
                    try {
                        final MonotonicSelection selected = monotonicSelection(
                                scores, starts.get(choice), direction);
                        if (best == null || selected.totalScore()
                                < best.totalScore()) {
                            best = selected;
                        }
                    } catch (final IllegalStateException noOrderedAssignment) {
                        // Another cyclic start or direction may fit this arc.
                    }
                }
            }
            if (best == null) {
                throw new IllegalArgumentException(
                        "Border targets cross or share a tissue position on arc "
                                + arc.id() + ". Adjust or release the conflicting points, then snap again.");
            }
            for (int index = 0; index < ordered.size(); index++) {
                final BoundaryFitMatch match = ordered.get(index);
                final Point2D selected = tissue.get(
                        best.tissueIndices().get(index)).point();
                if (!manual.contains(match.id())) {
                    if (!occupied.add(selected)) {
                        throw new IllegalArgumentException(
                                "Separate atlas exterior arcs snapped to the same tissue target. Adjust the placement before snapping again.");
                    }
                    targets.put(match.id(), selected);
                } else {
                    occupied.add(projections.get(match.id()).point());
                }
            }
        }
        final List<BoundaryFitMatch> snappedMatches = request.matches().stream()
                .map(match -> {
                    if (!match.included()) {
                        return match;
                    }
                    final boolean edited = manual.contains(match.id());
                    final Point2D target = edited
                            ? match.tissuePreviewPoint()
                            : Objects.requireNonNull(targets.get(match.id()),
                                    "Missing snapped target for " + match.id());
                    return new BoundaryFitMatch(match.id(),
                            match.atlasPreviewPoint(), target,
                            edited ? BoundaryFitMatchOrigin.USER_PLACED
                                    : BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                            true);
                }).toList();
        final var snapped = request.withMatches(snappedMatches);
        // Validate the actual projected endpoint order, including off-edge manual corrections.
        BoundaryArcConstraints.sample(snapped, BoundaryArcFitMode.CURRENT_BORDER);
        return snapped;
    }

    private static boolean insideAssignedSide(final BoundaryWarpRequest request, final Point2D point) {
        if (!request.sectionMode().hasJoinedSeam()) return true;
        final boolean positive = (request.targetSide() == ManualHemisphereWarp2D.AtlasSide.LEFT)
                != request.orientation().reflected();
        return (positive ? 1 : -1) * request.mappedAtlasMidline().signedDistance(point) > 1e-7;
    }

    private record TissueProjection(int segment, double fraction, Point2D point) {}

    private static TissueProjection projectToTissue(final Point2D point, final List<BoundaryFitSample> boundary) {
        double best = Double.POSITIVE_INFINITY;
        TissueProjection result = null;
        for (int index = 0; index < boundary.size(); index++) {
            final var a = boundary.get(index).point();
            final var b = boundary.get((index + 1) % boundary.size()).point();
            final double dx = b.x() - a.x(), dy = b.y() - a.y(), square = dx * dx + dy * dy;
            if (square < 1e-20) continue;
            final double fraction = Math.max(0, Math.min(1, ((point.x() - a.x()) * dx + (point.y() - a.y()) * dy) / square));
            final var projected = fraction == 0 ? a : fraction == 1 ? b
                    : new Point2D(a.x() + fraction * dx, a.y() + fraction * dy);
            final double error = distance(point, projected);
            if (error < best) { best = error; result = new TissueProjection(index, fraction, projected); }
        }
        return Objects.requireNonNull(result, "Tissue boundary has no usable segments");
    }

    /** Installed controls retain identity but follow their assigned contour order. */
    private static double boundaryPosition(
            final Point2D point, final BoundaryExteriorArc arc) {
        return arc.project(point).distanceAlong();
    }

    private static List<BoundaryFitSample> uniqueSamples(
            final List<BoundaryFitSample> samples) {
        final Set<Point2D> seen = new HashSet<>();
        return samples.stream().filter(sample -> seen.add(sample.point())).toList();
    }

    private static int minimumCoverageCount(
            final List<BoundaryExteriorArc> arcs) {
        long required = 0;
        for (final BoundaryExteriorArc arc : arcs) {
            required += arc.closed() ? MINIMUM_INCLUDED_MATCHES : 2;
        }
        return (int) Math.max(MINIMUM_INCLUDED_MATCHES, required);
    }

    private static List<AssignedBoundarySample> evenlySpacedAcrossArcs(
            final List<BoundaryExteriorArc> arcs,
            final int totalCount) {
        final int minimum = minimumCoverageCount(arcs);
        if (totalCount < minimum || totalCount > MAXIMUM_MATCHES) {
            throw new ManualWarpException(ManualWarpFailureKind.CONTROL_LIMIT,
                    "Every separate atlas exterior arc needs endpoint coverage; this side supports at most 48 Border points.",
                    "Required exterior coverage=" + minimum + ", requested=" + totalCount);
        }
        final int[] counts = new int[arcs.size()];
        long reserved = 0;
        double totalLength = 0;
        for (int index = 0; index < arcs.size(); index++) {
            final BoundaryExteriorArc arc = arcs.get(index);
            counts[index] = arc.closed() ? MINIMUM_INCLUDED_MATCHES : 2;
            reserved += counts[index];
            totalLength += arc.length();
        }
        int remaining = totalCount - (int) reserved;
        final double[] remainders = new double[arcs.size()];
        for (int index = 0; index < arcs.size(); index++) {
            final double share = remaining * arcs.get(index).length() / totalLength;
            final int whole = (int) Math.floor(share);
            counts[index] += whole;
            remainders[index] = share - whole;
        }
        int allocated = java.util.Arrays.stream(counts).sum();
        while (allocated < totalCount) {
            int best = 0;
            for (int index = 1; index < remainders.length; index++) {
                if (remainders[index] > remainders[best] + 1e-12
                        || (Math.abs(remainders[index] - remainders[best]) <= 1e-12
                                && arcs.get(index).id().compareTo(
                                        arcs.get(best).id()) < 0)) {
                    best = index;
                }
            }
            counts[best]++;
            remainders[best] = -1;
            allocated++;
        }
        final List<AssignedBoundarySample> result = new ArrayList<>(totalCount);
        for (int index = 0; index < arcs.size(); index++) {
            final BoundaryExteriorArc arc = arcs.get(index);
            final int count = counts[index];
            for (int position = 0; position < count; position++) {
                final double fraction = arc.closed()
                        ? position / (double) count
                        : position / (double) (count - 1);
                result.add(new AssignedBoundarySample(
                        arc.id(), arc.sampleAtFraction(fraction),
                        fraction * arc.length()));
            }
        }
        final Set<Point2D> unique = new HashSet<>();
        if (result.stream().anyMatch(value -> !unique.add(value.sample().point()))) {
            throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                    "The atlas exterior arcs overlap too closely to seed unique Border controls.",
                    "Exterior arc-length sampling produced duplicate points");
        }
        return List.copyOf(result);
    }

    private static List<AssignedBoundarySample> installedBorderAnchors(
            final BoundaryWarpRequest request,
            final List<ManualWarpControl> installed) {
        final List<AssignedBoundarySample> result = new ArrayList<>(installed.size());
        for (final ManualWarpControl control : installed) {
            final NearestArc nearest = nearestArc(control.targetPoint(),
                    request.exteriorArcs());
            result.add(new AssignedBoundarySample(nearest.arc().id(),
                    new BoundaryFitSample(control.targetPoint(), nearest.projection().sample().normal()),
                    nearest.projection().distanceAlong()));
        }
        final Map<String, Integer> order = new HashMap<>();
        for (int index = 0; index < request.exteriorArcs().size(); index++) {
            order.put(request.exteriorArcs().get(index).id(), index);
        }
        result.sort(Comparator.comparingInt(
                        (AssignedBoundarySample sample) -> order.get(sample.arcId()))
                .thenComparingDouble(AssignedBoundarySample::distanceAlong));
        return List.copyOf(result);
    }

    private static void requireEveryArcCovered(
            final List<BoundaryExteriorArc> arcs,
            final List<AssignedBoundarySample> anchors,
            final String label) {
        final Map<String, Long> counts = anchors.stream().collect(
                java.util.stream.Collectors.groupingBy(
                        AssignedBoundarySample::arcId,
                        java.util.stream.Collectors.counting()));
        for (final BoundaryExteriorArc arc : arcs) {
            final long required = arc.closed() ? MINIMUM_INCLUDED_MATCHES : 2;
            final long actual = counts.getOrDefault(arc.id(), 0L);
            if (actual < required) {
                throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                        label + " do not cover every separate atlas exterior arc. Keep the existing Border draft or explicitly clear the warp before changing its baseline.",
                        "Arc " + arc.id() + " has " + actual
                                + " controls; at least " + required + " are required");
            }
        }
    }

    private static NearestArc nearestArc(
            final Point2D point,
            final List<BoundaryExteriorArc> arcs) {
        BoundaryExteriorArc selected = null;
        BoundaryExteriorArc.Projection projection = null;
        double nearest = Double.POSITIVE_INFINITY;
        boolean tied = false;
        for (final BoundaryExteriorArc arc : arcs) {
            final BoundaryExteriorArc.Projection current = arc.project(point);
            if (current.residual() < nearest - 1e-7) {
                selected = arc;
                projection = current;
                nearest = current.residual();
                tied = false;
            } else if (Math.abs(current.residual() - nearest) <= 1e-7) {
                tied = true;
            }
        }
        if (selected == null || projection == null || tied) {
            throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                    "A Border control lies equally close to separate exterior arcs. Preserve the existing draft and review the atlas-side topology.",
                    "Exterior arc assignment is ambiguous");
        }
        return new NearestArc(selected, projection, nearest);
    }

    private record AssignedBoundarySample(
            String arcId,
            BoundaryFitSample sample,
            double distanceAlong) {}

    private record NearestArc(
            BoundaryExteriorArc arc,
            BoundaryExteriorArc.Projection projection,
            double distance) {}

    /**
     * Assigns unique tissue endpoints in one cyclic direction. Trying both
     * directions and several locally plausible starting samples retains the
     * current-placement seed while preventing crossed or duplicated pairs.
     */
    private static List<Suggested> monotonicSuggestions(
            final List<BoundaryFitSample> atlas,
            final List<BoundaryFitSample> tissue,
            final double diagonal,
            final Point2D atlasCentre) {
        final int anchorCount = atlas.size();
        final int tissueCount = tissue.size();
        if (anchorCount == 0 || tissueCount < anchorCount) {
            throw new IllegalArgumentException(
                    "Tissue and atlas boundaries cannot support the requested density");
        }
        final double[][] scores = new double[anchorCount][tissueCount];
        final double[][] normals = new double[anchorCount][tissueCount];
        for (int anchor = 0; anchor < anchorCount; anchor++) {
            for (int endpoint = 0; endpoint < tissueCount; endpoint++) {
                final double normal = dot(atlas.get(anchor).normal(),
                        tissue.get(endpoint).normal());
                normals[anchor][endpoint] = normal;
                scores[anchor][endpoint] = distance(
                        atlas.get(anchor).point(),
                        tissue.get(endpoint).point())
                        + 0.05 * diagonal * Math.max(0, 0.5 - normal);
            }
        }
        final List<Integer> starts = new ArrayList<>(tissueCount);
        for (int index = 0; index < tissueCount; index++) {
            starts.add(index);
        }
        starts.sort(Comparator.comparingDouble(
                (Integer index) -> scores[0][index])
                .thenComparingInt(Integer::intValue));
        final int startLimit = Math.min(16, starts.size());
        MonotonicSelection best = null;
        for (int startChoice = 0; startChoice < startLimit; startChoice++) {
            final int start = starts.get(startChoice);
            for (final int direction : new int[]{1, -1}) {
                final MonotonicSelection candidate = monotonicSelection(
                        scores, start, direction);
                if (best == null || candidate.totalScore()
                        < best.totalScore() - 1e-12) {
                    best = candidate;
                }
            }
        }
        final MonotonicSelection selected = Objects.requireNonNull(best);
        final List<Suggested> proposals = new ArrayList<>(anchorCount);
        for (int index = 0; index < anchorCount; index++) {
            final int tissueIndex = selected.tissueIndices().get(index);
            final double score = scores[index][tissueIndex];
            final double normal = normals[index][tissueIndex];
            proposals.add(new Suggested(atlas.get(index),
                    tissue.get(tissueIndex), score,
                    angle(atlas.get(index).point(), atlasCentre),
                    score <= 0.35 * diagonal && normal >= -0.25));
        }
        return List.copyOf(proposals);
    }

    private static MonotonicSelection monotonicSelection(
            final double[][] scores,
            final int start,
            final int direction) {
        final int anchorCount = scores.length;
        final int tissueCount = scores[0].length;
        double[] previous = new double[tissueCount];
        java.util.Arrays.fill(previous, Double.POSITIVE_INFINITY);
        previous[0] = scores[0][start];
        final int[][] predecessor = new int[anchorCount][tissueCount];
        for (final int[] row : predecessor) {
            java.util.Arrays.fill(row, -1);
        }
        for (int anchor = 1; anchor < anchorCount; anchor++) {
            final double[] current = new double[tissueCount];
            java.util.Arrays.fill(current, Double.POSITIVE_INFINITY);
            double prefixCost = Double.POSITIVE_INFINITY;
            int prefixRank = -1;
            for (int rank = 0; rank < tissueCount; rank++) {
                if (rank > 0 && prefixRank >= 0) {
                    final int tissueIndex = cyclicIndex(
                            start, direction, rank, tissueCount);
                    current[rank] = prefixCost
                            + scores[anchor][tissueIndex];
                    predecessor[anchor][rank] = prefixRank;
                }
                if (previous[rank] < prefixCost) {
                    prefixCost = previous[rank];
                    prefixRank = rank;
                }
            }
            previous = current;
        }
        int finalRank = -1;
        double total = Double.POSITIVE_INFINITY;
        for (int rank = 0; rank < tissueCount; rank++) {
            if (previous[rank] < total) {
                total = previous[rank];
                finalRank = rank;
            }
        }
        if (finalRank < 0) {
            throw new IllegalStateException(
                    "No monotonic boundary assignment was found");
        }
        final int[] ranks = new int[anchorCount];
        ranks[anchorCount - 1] = finalRank;
        for (int anchor = anchorCount - 1; anchor > 0; anchor--) {
            ranks[anchor - 1] = predecessor[anchor][ranks[anchor]];
        }
        final List<Integer> tissueIndices = new ArrayList<>(anchorCount);
        for (final int rank : ranks) {
            tissueIndices.add(cyclicIndex(
                    start, direction, rank, tissueCount));
        }
        return new MonotonicSelection(tissueIndices, total);
    }

    private static int cyclicIndex(
            final int start,
            final int direction,
            final int rank,
            final int size) {
        return Math.floorMod(start + direction * rank, size);
    }

    private static List<BoundaryFitSample> uniqueAngularOrder(
            final List<BoundaryFitSample> samples) {
        final Point2D centre = centroid(samples.stream()
                .map(BoundaryFitSample::point).toList());
        final Set<Point2D> seen = new HashSet<>();
        final List<BoundaryFitSample> ordered = new ArrayList<>();
        samples.stream().sorted(Comparator.comparingDouble(sample ->
                angle(sample.point(), centre))).forEach(sample -> {
                    if (seen.add(sample.point())) {
                        ordered.add(sample);
                    }
                });
        return List.copyOf(ordered);
    }

    private static double angle(
            final Point2D point,
            final Point2D centre) {
        double value = Math.atan2(point.y() - centre.y(),
                point.x() - centre.x());
        if (value < 0) {
            value += 2 * Math.PI;
        }
        return value;
    }

    private static double dot(
            final Point2D first,
            final Point2D second) {
        return first.x() * second.x() + first.y() * second.y();
    }

    /** Produces a locally supported ghost from the current finite pairs. */
    public BoundaryWarpPreview preview(final BoundaryWarpRequest request) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(
                request, "request");
        requireBoundarySamples(checked);
        final List<BoundaryFitMatch> included = checked.matches().stream()
                .filter(BoundaryFitMatch::included).toList();
        if (included.isEmpty()) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.TOO_FEW_CONTROLS,
                    "Match one atlas border point to show a provisional warp.",
                    "No included outer-border pairs");
        }
        return new BoundaryWarpPreview(checked,
                new BoundaryWarpPreviewField(checked, included),
                inputHash(checked, "PROVISIONAL"));
    }

    /** Fits and fully audits the current included manual pairs. */
    public BoundaryWarpCandidate solve(final BoundaryWarpRequest request) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(
                request, "request");
        requireBoundarySamples(checked);
        final List<BoundaryFitMatch> included = checked.matches().stream()
                .filter(BoundaryFitMatch::included).toList();
        if (included.size() < MINIMUM_INCLUDED_MATCHES) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.TOO_FEW_CONTROLS,
                    "Add at least four well-spaced atlas-to-tissue border pairs before applying.",
                    "Manual outer-border pair count=" + included.size());
        }
        requireCoverage(checked, included);
        requireSafeBaseline(checked);
        return solveAt(checked, checked.matches(), 1.0);
    }

    /**
     * Returns the largest deterministic audited fraction of a finite request.
     * The candidate retains the reviewer's requested endpoints separately
     * from the endpoints used by the safe field.
     */
    public BoundaryWarpCandidate solveSafestStep(
            final BoundaryWarpRequest request) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(
                request, "request");
        requireBoundarySamples(checked);
        final List<BoundaryFitMatch> included = checked.matches().stream()
                .filter(BoundaryFitMatch::included).toList();
        if (included.size() < MINIMUM_INCLUDED_MATCHES) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.TOO_FEW_CONTROLS,
                    "Add at least four well-spaced atlas-to-tissue border pairs before applying.",
                    "Manual outer-border pair count=" + included.size());
        }
        requireCoverage(checked, included);
        requireSafeBaseline(checked);
        try {
            return solveAt(checked, checked.matches(), 1.0);
        } catch (final RuntimeException fullRequestFailure) {
            BoundaryWarpCandidate best = null;
            double lower = 0;
            double upper = 1;
            for (int iteration = 0;
                    iteration < SAFE_STEP_BISECTION_ITERATIONS;
                    iteration++) {
                final double fraction = (lower + upper) * 0.5;
                try {
                    best = solveAt(checked,
                            interpolateMatches(checked, fraction),
                            fraction);
                    lower = fraction;
                } catch (final RuntimeException unsafe) {
                    upper = fraction;
                }
            }
            if (best != null && best.safeStepFraction()
                    >= MINIMUM_SAFE_STEP_FRACTION) {
                return best.withLimitingSafetyReport(
                        safetyReport(fullRequestFailure,
                                checked.targetSide()));
            }
            throw fullRequestFailure;
        }
    }

    private static ManualWarpSafetyReport safetyReport(
            final RuntimeException failure,
            final ManualHemisphereWarp2D.AtlasSide side) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ManualWarpException manual) {
                if (manual.safetyReport().isPresent()) {
                    return manual.safetyReport().orElseThrow();
                }
                final ManualWarpSafetyGate gate = switch (manual.kind()) {
                    case FOLD_RISK -> ManualWarpSafetyGate.DETERMINANT;
                    case EXCESSIVE_STRETCH ->
                            ManualWarpSafetyGate.ANISOTROPY;
                    case EXCESSIVE_DISPLACEMENT ->
                            ManualWarpSafetyGate.DISPLACEMENT;
                    case OUTSIDE_WORKSPACE ->
                            ManualWarpSafetyGate.WORKSPACE;
                    case CONTROL_LIMIT ->
                            ManualWarpSafetyGate.CONTROL_CAPACITY;
                    case INVALID_CONTROL ->
                            ManualWarpSafetyGate.CONTROL_TOPOLOGY;
                    default -> ManualWarpSafetyGate.UNKNOWN;
                };
                return ManualWarpSafetyReport.unmeasured(gate, side, null,
                        manual.technicalDetail());
            }
            current = current.getCause();
        }
        return ManualWarpSafetyReport.unmeasured(
                ManualWarpSafetyGate.UNKNOWN, side, null,
                failure.getMessage());
    }

    /**
     * Completes automatic work only after the requested curve has been audited;
     * origin-aware mode also rejects an unchanged boundary that remains separated
     * from the detected tissue edge.
     */
    public BoundaryWarpCandidate solveAutomatic(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled) {
        return solveAutomatic(request, cancelled, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /**
     * Completes an automatic request using an explicit arc-fitting behavior.
     * Target provenance remains in the request and is not used as a proxy for
     * the selected fitting path.
     */
    public BoundaryWarpCandidate solveAutomatic(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled,
            final BoundaryArcFitMode arcFitMode) {
        final var candidate = solveStrict(request, cancelled, arcFitMode);
        double maximumGap = 0;
        BoundaryArcConstraints.Sample limitingGapSample = null;
        final var automaticAudit = BoundaryArcConstraints.auditSamples(
                request, candidate.validatedWarp(), arcFitMode);
        for (final var sample : automaticAudit) {
            checkCancelled(cancelled);
            final var before = request.priorWarp().map(w -> w.apply(request.targetSide(), sample.source()))
                    .orElse(sample.source());
            final var after = candidate.validatedWarp().apply(request.targetSide(), sample.source());
            if (distance(before, after) >= 1e-6) return candidate;
        }
        // Only endpoint gaps are a meaningful no-op check. CURRENT_BORDER
        // intentionally smooths between dots and may leave detector-detail
        // differences along those intervening arcs.
        for (final var match : request.matches()) {
            if (!match.included()) continue;
            final var source = request.baselineFor(match.id()).sourcePoint();
            final var after = candidate.validatedWarp().apply(request.targetSide(), source);
            final double gap = distance(after, projectToTissue(after, request.tissueBoundary()).point());
            if (gap > maximumGap) {
                maximumGap = gap;
                limitingGapSample = new BoundaryArcConstraints.Sample(source, match.tissuePreviewPoint());
            }
        }
        // CURRENT_BORDER deliberately follows the same smooth atlas-curve model
        // as the manual reset/drag flow. It may omit detector micro-detail between
        // moved dots, but an unchanged result must still reject an appreciable
        // gap to the cyan edge rather than report a no-op as success.
        if (maximumGap > BoundaryArcConstraints.AUDIT_TOLERANCE)
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                    "No boundary movement was possible with the preserved point edits; largest cyan gap %.1f preview px near (%.1f, %.1f). "
                            + "Move the manual targets to the tissue edge, or use Reset point edits before snapping again.",
                    maximumGap, limitingGapSample.source().x(), limitingGapSample.source().y()));
        return candidate;
    }

    /** Fits every accepted Border arc and assigned endpoint; never shortens a request. */
    public BoundaryWarpCandidate solveStrict(final BoundaryWarpRequest request) {
        return solveStrict(request, () -> false, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    public BoundaryWarpCandidate solveStrict(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled) {
        return solveStrict(request, cancelled, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Fits all accepted arcs using an explicit curve-fitting behavior. */
    public BoundaryWarpCandidate solveStrict(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled,
            final BoundaryArcFitMode arcFitMode) {
        final var locality = new StrictBorderLocality(Objects.requireNonNull(request), cancelled);
        try (var progress = ManualWarpProgress.childRange(0, 100)) {
            progress.report(0, "Preparing the complete Border fit");
            final BoundaryWarpCandidate result;
            try {
                result = solveStrictCorrespondences(request, cancelled, arcFitMode, locality);
            } catch (IllegalArgumentException originalTopologyUnavailable) {
                checkCancelled(cancelled);
                // An installed field already has an audited topology. Preserve
                // both matching modes before repairing its exterior. Every
                // attempt retains the same original protected core.
                if (locality.usesConformingExterior()) throw originalTopologyUnavailable;
                locality.enableConformingExterior();
                progress.report(15, "Repairing the Border transition mesh");
                final var repaired = solveStrictCorrespondences(request, cancelled, arcFitMode, locality);
                progress.report(100, "Border fit passed complete-curve validation");
                return repaired;
            }
            progress.report(100, "Border fit passed complete-curve validation");
            return result;
        }
    }

    private BoundaryWarpCandidate solveStrictCorrespondences(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled, final BoundaryArcFitMode arcFitMode,
            final StrictBorderLocality locality) {
        try {
            return solveStrict(request, cancelled, arcFitMode, false, locality);
        } catch (IllegalArgumentException fixedCorrespondenceUnavailable) {
            checkCancelled(cancelled);
            ManualWarpProgress.report(15, "Retrying with ordered tangential Border matching");
            // Start with stable parameters, then permit ordered tangential
            // motion without unnecessarily bunching samples onto one corner.
            return solveStrict(request, cancelled, arcFitMode, true, locality);
        }
    }

    private BoundaryWarpCandidate solveStrict(final BoundaryWarpRequest request,
            final java.util.function.BooleanSupplier cancelled,
            final BoundaryArcFitMode arcFitMode, final boolean slidingCorrespondence,
            final StrictBorderLocality locality) {
        checkCancelled(cancelled);
        final var checked = Objects.requireNonNull(request, "request");
        requireBoundarySamples(checked);
        final var included = checked.matches().stream().filter(BoundaryFitMatch::included).toList();
        if (included.size() < MINIMUM_INCLUDED_MATCHES)
            throw new IllegalArgumentException(
                    "Keep at least four well-spaced border points included");
        requireCoverage(checked, included);
        final var priorConstraints =
                checked.priorWarp()
                        .map(ManualHemisphereWarp2D::constraints)
                        .orElse(new ManualWarpConstraints(Set.of(), List.of(), Set.of()));
        final var controls =
                new ArrayList<>(
                        checked.priorControls().stream()
                                .filter(
                                        c ->
                                                c.atlasSide() != checked.targetSide()
                                                        || !c.groupId().equals(GROUP_ID))
                                .toList());
        final var pins = new HashSet<>(priorConstraints.anchoredControlIds());
        final var released = new HashSet<>(priorConstraints.releasedBorderControlIds());
        for (var c : checked.priorControls())
            if (c.atlasSide() == checked.targetSide() && c.groupId().equals(GROUP_ID)) {
                pins.remove(c.id());
                released.remove(c.id());
            }
        for (var match : checked.matches()) {
            final var base = checked.baselineFor(match.id());
            controls.add(
                    new ManualWarpControl(
                            base.controlId(),
                            checked.targetSide(),
                            ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR,
                            GROUP_ID,
                            base.sourcePoint(),
                            match.included() ? match.tissuePreviewPoint() : base.targetPoint()));
            if (match.included()) pins.add(base.controlId());
            else released.add(base.controlId());
        }
        requireCapacity(controls, checked.targetSide());
        final var anchors =
                new ArrayList<>(
                        priorConstraints.boundaryAnchors().stream()
                                .filter(a -> a.side() != checked.targetSide())
                                .toList());
        ManualHemisphereWarp2D guide = null;
        try (var guideProgress = ManualWarpProgress.childRange(0, 15)) {
            guideProgress.report(0, "Fitting the included Border endpoints");
            try {
                guide =
                        ManualHemisphereWarp2D.fitConstrained(
                                checked.priorWarp(),
                                controls,
                                new ManualWarpConstraints(pins, anchors, released),
                                checked.orientation(),
                                checked.sectionMode(),
                                checked.mappedAtlasMidline(),
                                checked.previewWidth(),
                                checked.previewHeight(), 0, BoundaryArcConstraints.none(), cancelled,
                                locality);
                guideProgress.report(100, "Border endpoint guide fitted");
            } catch (final IllegalArgumentException unavailableGuide) {
                // The optional endpoint-only guide may be infeasible even when dense
                // curve support helps. The complete fit below remains authoritative.
                guideProgress.report(100, "Endpoint guide unavailable; fitting the complete Border curve");
            }
        }
        checkCancelled(cancelled);
        final var initialSamples =
                !slidingCorrespondence || guide == null
                        ? BoundaryArcConstraints.sample(checked, arcFitMode)
                        : BoundaryArcConstraints.sample(checked, guide, arcFitMode);
        for (var sample : initialSamples)
            anchors.add(
                    new ManualWarpConstraints.BoundaryAnchor(
                            checked.targetSide(), sample.source(), sample.target()));
        ManualHemisphereWarp2D validated = null;
        boolean tightened = false;
        for (int refinement = 0; refinement < 24; refinement++) {
            checkCancelled(cancelled);
            final int refinementStart = 15 + refinement * 60 / 24;
            final int refinementEnd = 15 + (refinement + 1) * 60 / 24;
            try (var refinementProgress = ManualWarpProgress.childRange(refinementStart, refinementEnd)) {
            final var projector =
                    !slidingCorrespondence ? BoundaryArcConstraints.none() : guide == null
                            ? BoundaryArcConstraints.targetProjector(checked, arcFitMode)
                            : BoundaryArcConstraints.targetProjector(checked, guide, arcFitMode);
            // The exact endpoint fit is already a valid field. Refine its
            // intervening arcs rather than restarting the whole move from
            // identity, whose straight-line continuation can fold needlessly.
            final var passPrior = validated != null ? Optional.of(validated)
                    : guide != null ? Optional.of(guide) : checked.priorWarp();
            final var passConstraints = new ManualWarpConstraints(pins, anchors, released);
            final java.util.function.DoubleFunction<ManualHemisphereWarp2D> fit = tolerance ->
                    ManualHemisphereWarp2D.fitConstrained(
                            passPrior, controls, passConstraints,
                            checked.orientation(), checked.sectionMode(), checked.mappedAtlasMidline(),
                            checked.previewWidth(), checked.previewHeight(), tolerance, projector, cancelled,
                            locality);
            // Once the remaining gaps are subpixel, tighten normal slack so
            // rounding a raster corner cannot repeatedly leave it just outside
            // the whole-curve tolerance. Both attempts still fit the full move.
            final double tolerance = tightened ? .3 : .4;
            try {
                validated = fit.apply(tolerance);
            } catch (IllegalArgumentException infeasibleTighterFit) {
                if (tolerance == .4) throw infeasibleTighterFit;
                validated = fit.apply(.4);
            }
            checkCancelled(cancelled);
            guide = validated;
            final var candidate = validated;
            final double maximumAcceptedArcGap = BoundaryArcConstraints.auditTolerance(arcFitMode);
            final var missing =
                    BoundaryArcConstraints.auditSamples(checked, candidate, arcFitMode).stream()
                            .filter(
                                    sample ->
                                            distance(
                                                            candidate.apply(
                                                                    checked.targetSide(),
                                                                    sample.source()),
                                                            sample.target())
                                                    > maximumAcceptedArcGap)
                            .toList();
            if (missing.isEmpty()) {
                refinementProgress.report(100, "Border refinement " + (refinement + 1) + " passed arc audit");
                break;
            }
            final double maximumGap = missing.stream().mapToDouble(sample ->
                    distance(candidate.apply(checked.targetSide(), sample.source()), sample.target()))
                    .max().orElse(0);
            if (refinement == 23) {
                final var limiting = missing.stream()
                        .max(Comparator.comparingDouble(sample -> distance(
                                candidate.apply(checked.targetSide(), sample.source()),
                                sample.target())))
                        .orElseThrow();
                final var location = candidate.apply(checked.targetSide(), limiting.source());
                final double limit = BoundaryArcConstraints.auditTolerance(arcFitMode);
                final String detail = String.format(Locale.ROOT,
                        "Between-dot border curve gap %.6f preview px exceeds the %.6f px fit tolerance near preview (%.1f, %.1f).",
                        maximumGap, limit, location.x(), location.y());
                final var report = ManualWarpSafetyReport.measured(
                        ManualWarpSafetyGate.UNKNOWN, maximumGap, limit,
                        checked.targetSide(), location,
                        "The between-dot border curve remains outside the selected fit tolerance.");
                throw new ManualWarpException(ManualWarpFailureKind.UNKNOWN,
                        "The complete border could not meet the between-dot curve tolerance; the largest remaining gap was "
                                + String.format(Locale.ROOT, "%.2f preview px near preview (%.1f, %.1f). ",
                                        maximumGap, location.x(), location.y())
                                + "Adjust or release the conflicting arc.",
                        detail, report);
            }
            if (!tightened && maximumGap < BoundaryArcConstraints.OUTLINE_TOLERANCE + .1) {
                // Restart normal-slack refinement from the achieved ordered
                // correspondence, not stale requested centers from earlier passes.
                anchors.clear();
                anchors.addAll(validated.constraints().boundaryAnchors());
                tightened = true;
                refinementProgress.report(100, "Border targets tightened after arc audit");
                continue;
            }
            // Add the worst gaps first and avoid nearly duplicate sources.
            // Later passes resolve small corners without rebuilding the valid mesh.
            final double spacing = refinement == 0 ? 2.0 : .02;
            final var ranked = missing.stream()
                    .sorted(Comparator.comparingDouble((BoundaryArcConstraints.Sample sample) ->
                            distance(candidate.apply(checked.targetSide(), sample.source()),
                                    sample.target())).reversed())
                    .toList();
            for (var sample : ranked) {
                if (anchors.stream()
                        .noneMatch(
                                a ->
                                        a.side() == checked.targetSide()
                                                && distance(a.source(), sample.source()) < spacing)) {
                    if (anchors.size() >= 16_000)
                        throw new IllegalArgumentException(
                                "The accepted border exceeds the fitting detail limit. Simplify or release the irregular arc.");
                    anchors.add(
                            new ManualWarpConstraints.BoundaryAnchor(
                                    checked.targetSide(), sample.source(), sample.target()));
                }
            }
            refinementProgress.report(100, "Border refinement " + (refinement + 1) + " constraints updated");
            }
        }
        try (var retentionProgress = ManualWarpProgress.childRange(75, 90)) {
            retentionProgress.report(0, "Retaining every accepted Border edge");
            validated = ManualHemisphereWarp2D.retainBoundary(validated, checked.targetSide(),
                    BoundaryArcConstraints.retentionChains(checked, validated, arcFitMode), cancelled,
                    locality);
            ManualHemisphereWarp2D.auditStrictBorderCore(validated, locality, cancelled);
            retentionProgress.report(100, "Every accepted Border edge retained");
        }
        checkCancelled(cancelled);
        double maximumEndpointResidual = 0;
        for (final var match : checked.matches()) {
            if (!match.included()) continue;
            final double residual = distance(
                    validated.apply(checked.targetSide(),
                            checked.baselineFor(match.id()).sourcePoint()),
                    match.tissuePreviewPoint());
            maximumEndpointResidual = Math.max(maximumEndpointResidual, residual);
        }
        if (maximumEndpointResidual > 1e-6)
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                    "The retained Border endpoints differ from their exact requested positions by %.9f preview px.",
                    maximumEndpointResidual));
        ManualWarpProgress.report(95, "Auditing complete Border residuals");
        if (BoundaryArcConstraints.maximumResidual(checked, validated, arcFitMode)
                > BoundaryArcConstraints.auditTolerance(arcFitMode))
            throw new IllegalArgumentException(
                    "The retained border exceeds the selected inter-dot outline tolerance; no changes were installed.");
        final var replacement =
                validated.controls().stream()
                        .filter(
                                c ->
                                        c.atlasSide() == checked.targetSide()
                                                && c.groupId().equals(GROUP_ID))
                        .toList();
        return new BoundaryWarpCandidate(
                checked,
                checked.matches(),
                checked.matches(),
                1.0,
                replacement,
                validated,
                new BoundaryWarpPreviewMapping(checked.priorWarp(), validated),
                SOLVER_REVISION,
                inputHash(checked, arcFitMode.algorithmIdentity()));
    }

    private BoundaryWarpCandidate solveAt(
            final BoundaryWarpRequest checked,
            final List<BoundaryFitMatch> auditedMatches,
            final double safeStepFraction) {
        final List<BoundaryFitMatch> included = auditedMatches.stream()
                .filter(BoundaryFitMatch::included).toList();
        final List<ManualWarpControl> retained = checked.priorControls()
                .stream().filter(control ->
                        control.atlasSide() != checked.targetSide()
                                || !control.groupId().equals(GROUP_ID))
                .toList();
        final List<ManualWarpControl> replacement = new ArrayList<>();
        for (final BoundaryFitMatch match : included) {
            final BoundaryWarpBaselinePoint baseline = checked.baselineFor(
                    match.id());
            replacement.add(new ManualWarpControl(baseline.controlId(),
                    checked.targetSide(),
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR,
                    GROUP_ID, baseline.sourcePoint(),
                    match.tissuePreviewPoint()));
        }
        preserveInstalledBoundary(checked, replacement);
        final List<ManualWarpControl> combined = new ArrayList<>(retained);
        combined.addAll(replacement);
        requireCapacity(combined, checked.targetSide());
        final ManualHemisphereWarp2D validated = ManualHemisphereWarp2D.fit(
                combined, checked.orientation(), checked.sectionMode(),
                checked.mappedAtlasMidline(), checked.previewWidth(),
                checked.previewHeight());
        final BoundaryWarpPreviewMapping delta = new BoundaryWarpPreviewMapping(
                checked.priorWarp(), validated);
        for (final ManualWarpControl control : replacement) {
            final Point2D mapped = validated.apply(
                    checked.targetSide(), control.sourcePoint());
            if (distance(mapped, control.targetPoint()) > 1e-6) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.INVALID_CONTROL,
                        "The proposed border pairs could not be reproduced exactly. Move the pairs farther apart and try again.",
                        "Outer-boundary endpoint interpolation error="
                                + distance(mapped, control.targetPoint()));
            }
        }
        return new BoundaryWarpCandidate(checked, checked.matches(),
                auditedMatches, safeStepFraction, replacement, validated,
                delta, SOLVER_REVISION,
                inputHash(checked, "LEGACY_ENDPOINTS"));
    }

    /** An exclusion removes a new constraint, never an already applied deformation. */
    private static void preserveInstalledBoundary(
            final BoundaryWarpRequest request,
            final List<ManualWarpControl> controls) {
        final Set<String> replaced = new HashSet<>();
        controls.forEach(control -> replaced.add(control.id()));
        request.priorControls().stream().filter(control ->
                control.atlasSide() == request.targetSide()
                        && control.groupId().equals(GROUP_ID)
                        && !replaced.contains(control.id()))
                .forEach(controls::add);
    }

    private void requireSafeBaseline(final BoundaryWarpRequest request) {
        try {
            final List<ManualWarpControl> installed = request.priorControls().stream()
                    .filter(control -> control.atlasSide() == request.targetSide()
                            && control.groupId().equals(GROUP_ID)).toList();
            if (!installed.isEmpty() && request.matches().stream()
                    .filter(BoundaryFitMatch::included).anyMatch(match -> {
                        final BoundaryWarpBaselinePoint baseline = request.baselineFor(match.id());
                        return installed.stream().noneMatch(control -> control.id().equals(baseline.controlId())
                                && control.sourcePoint().equals(baseline.sourcePoint()));
                    })) {
                throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                        "Re-suggest at the applied Border density before calculating.",
                        "New Border control topology cannot preserve the exact installed field");
            }
            solveAtBaseline(request);
        } catch (final RuntimeException topologyFailure) {
            final ManualWarpSafetyReport report =
                    ManualWarpSafetyReport.unmeasured(
                            ManualWarpSafetyGate.CONTROL_TOPOLOGY,
                            request.targetSide(), null,
                            "The requested density or exclusions changed the outer-boundary control topology before any endpoint movement.");
            final String technicalDetail = topologyFailure
                    instanceof ManualWarpException manual
                    ? manual.technicalDetail() : topologyFailure.getMessage();
            final ManualWarpException rejected = new ManualWarpException(
                    ManualWarpFailureKind.INVALID_CONTROL,
                    request.priorWarp().isPresent()
                            ? "The edited Border points cannot preserve the applied warp. Keep the applied border and continue, or edit the pairs and calculate again."
                            : "These Border points cannot form a valid starting mesh. Edit the pairs or adjust Setup, then calculate again.",
                    technicalDetail, report);
            rejected.initCause(topologyFailure);
            throw rejected;
        }
    }

    private void solveAtBaseline(final BoundaryWarpRequest request) {
        final List<BoundaryFitMatch> baselineMatches = interpolateMatches(
                request, 0);
        final List<BoundaryFitMatch> included = baselineMatches.stream()
                .filter(BoundaryFitMatch::included).toList();
        final List<ManualWarpControl> retained = request.priorControls()
                .stream().filter(control ->
                        control.atlasSide() != request.targetSide()
                                || !control.groupId().equals(GROUP_ID))
                .toList();
        final List<ManualWarpControl> combined = new ArrayList<>(retained);
        for (final BoundaryFitMatch match : included) {
            final BoundaryWarpBaselinePoint baseline = request.baselineFor(
                    match.id());
            combined.add(new ManualWarpControl(baseline.controlId(),
                    request.targetSide(),
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR,
                    GROUP_ID, baseline.sourcePoint(),
                    baseline.targetPoint()));
        }
        preserveInstalledBoundary(request, combined);
        requireCapacity(combined, request.targetSide());
        final ManualHemisphereWarp2D fitted = ManualHemisphereWarp2D.fit(
                combined, request.orientation(), request.sectionMode(),
                request.mappedAtlasMidline(), request.previewWidth(),
                request.previewHeight());
        for (final BoundaryFitMatch match : included) {
            final BoundaryWarpBaselinePoint baseline = request.baselineFor(
                    match.id());
            final Point2D mapped = fitted.apply(request.targetSide(),
                    baseline.sourcePoint());
            if (distance(mapped, baseline.targetPoint()) > 1e-6) {
                throw new ManualWarpException(
                        ManualWarpFailureKind.INVALID_CONTROL,
                        "The changed Border topology cannot reproduce its installed baseline exactly.",
                        "Baseline endpoint interpolation error="
                                + distance(mapped,
                                        baseline.targetPoint()));
            }
        }
    }

    private static List<BoundaryFitMatch> interpolateMatches(
            final BoundaryWarpRequest request,
            final double fraction) {
        return request.matches().stream().map(match -> {
            if (!match.included()) {
                return match;
            }
            final Point2D baseline = request.baselineFor(
                    match.id()).targetPoint();
            final Point2D tissue = match.tissuePreviewPoint();
            return match.withTissuePoint(new Point2D(
                    baseline.x() + fraction * (tissue.x() - baseline.x()),
                    baseline.y() + fraction * (tissue.y() - baseline.y())));
        }).toList();
    }

    private static void requireBoundarySamples(
            final BoundaryWarpRequest request) {
        if (request.atlasBoundary().size() < MINIMUM_INCLUDED_MATCHES
                || request.tissueBoundary().size()
                < MINIMUM_INCLUDED_MATCHES) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.INVALID_CONTROL,
                    "There is not enough usable outer border on this side. Reposition the atlas or edit the tissue crop first.",
                    "Insufficient atlas or tissue exterior samples");
        }
    }

    private static void requireCoverage(
            final BoundaryWarpRequest request,
            final List<BoundaryFitMatch> matches) {
        final double diagonal = Math.hypot(
                request.previewWidth(), request.previewHeight());
        double atlasSpan = 0;
        double tissueSpan = 0;
        double maximumTriangleAreaTwice = 0;
        for (int first = 0; first < matches.size(); first++) {
            for (int second = first + 1; second < matches.size(); second++) {
                atlasSpan = Math.max(atlasSpan, distance(
                        matches.get(first).atlasPreviewPoint(),
                        matches.get(second).atlasPreviewPoint()));
                tissueSpan = Math.max(tissueSpan, distance(
                        matches.get(first).tissuePreviewPoint(),
                        matches.get(second).tissuePreviewPoint()));
                for (int third = second + 1;
                        third < matches.size(); third++) {
                    maximumTriangleAreaTwice = Math.max(
                            maximumTriangleAreaTwice, Math.abs(cross(
                                    matches.get(first).atlasPreviewPoint(),
                                    matches.get(second).atlasPreviewPoint(),
                                    matches.get(third).atlasPreviewPoint())));
                }
            }
        }
        if (atlasSpan < 0.08 * diagonal || tissueSpan < 0.08 * diagonal
                || maximumTriangleAreaTwice < 0.00035 * diagonal * diagonal) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.INVALID_CONTROL,
                    "Spread the border pairs farther around the tissue edge; clustered pairs cannot define a safe warp.",
                    "Insufficient manual border-pair coverage: atlasSpan="
                            + atlasSpan + ", tissueSpan=" + tissueSpan
                            + ", area2=" + maximumTriangleAreaTwice);
        }
    }

    private static void requireCapacity(
            final List<ManualWarpControl> controls,
            final ManualHemisphereWarp2D.AtlasSide side) {
        final long count = controls.stream().filter(control ->
                control.atlasSide() == side).count();
        final long boundary = controls.stream().filter(control ->
                control.atlasSide() == side && control.origin()
                        == ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR)
                .count();
        if (count > ManualHemisphereWarp2D.MAXIMUM_CONTROLS_PER_SIDE) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.CONTROL_LIMIT,
                    "This side already has too many points for a border group. Reduce a grid or structure group, or reset the side.",
                    "Manual outer-border capacity exceeded: " + count);
        }
        if (boundary
                > ManualHemisphereWarp2D.MAXIMUM_BOUNDARY_CONTROLS_PER_SIDE) {
            throw new ManualWarpException(
                    ManualWarpFailureKind.CONTROL_LIMIT,
                    "This side supports at most 48 outer-border points. Choose a lower density or restart the border.",
                    "Manual outer-border count=" + boundary);
        }
    }

    private static String inputHash(
            final BoundaryWarpRequest request,
            final String curveFitPolicy) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, SOLVER_REVISION);
            update(digest, curveFitPolicy);
            update(digest, request.contentRevision());
            update(digest, request.sourceHash());
            update(digest, request.atlasHash());
            update(digest, request.previewWidth());
            update(digest, request.previewHeight());
            update(digest, request.targetSide().name());
            update(digest, request.orientation().name());
            update(digest, request.sectionMode().name());
            update(digest, request.mappedAtlasMidline().dorsal().x());
            update(digest, request.mappedAtlasMidline().dorsal().y());
            update(digest, request.mappedAtlasMidline().ventral().x());
            update(digest, request.mappedAtlasMidline().ventral().y());
            update(digest, request.precondition().planeSha256());
            update(digest, request.precondition().previewDomainSha256());
            update(digest, request.precondition().reviewedSupportSha256().orElse(""));
            update(digest, request.precondition().tissueClippingEnabled() ? 1L : 0L);
            update(digest, request.precondition().halfAtlasCoverage().name());
            update(digest, request.precondition().outlineWarpSha256().orElse(""));
            update(digest, request.precondition().priorWarpSha256()
                    .orElse(""));
            update(digest, request.tissueBoundary().size());
            for (final var sample : request.tissueBoundary()) {
                update(digest, sample.point().x()); update(digest, sample.point().y());
                update(digest, sample.normal().x()); update(digest, sample.normal().y());
            }
            update(digest, request.exteriorArcs().size());
            for (final var arc : request.exteriorArcs()) {
                update(digest, arc.id());
                update(digest, arc.closed() ? 1L : 0L);
                update(digest, arc.samples().size());
                for (final var sample : arc.samples()) {
                    update(digest, sample.point().x()); update(digest, sample.point().y());
                    update(digest, sample.normal().x()); update(digest, sample.normal().y());
                }
            }
            update(digest, request.matches().size());
            for (final BoundaryFitMatch match : request.matches()) {
                final BoundaryWarpBaselinePoint baseline =
                        request.baselineFor(match.id());
                update(digest, match.id());
                update(digest, request.matchArcIds().get(match.id()));
                update(digest, match.included() ? 1L : 0L);
                update(digest, match.origin().name());
                update(digest, baseline.controlId());
                update(digest, baseline.sourcePoint().x());
                update(digest, baseline.sourcePoint().y());
                update(digest, baseline.targetPoint().x());
                update(digest, baseline.targetPoint().y());
                update(digest, match.atlasPreviewPoint().x());
                update(digest, match.atlasPreviewPoint().y());
                update(digest, match.tissuePreviewPoint().x());
                update(digest, match.tissuePreviewPoint().y());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable",
                    impossible);
        }
    }

    private static Point2D centroid(final List<Point2D> points) {
        double x = 0;
        double y = 0;
        for (final Point2D point : points) {
            x += point.x();
            y += point.y();
        }
        return new Point2D(x / points.size(), y / points.size());
    }

    private static double cross(final Point2D first,
            final Point2D second, final Point2D third) {
        return (second.x() - first.x()) * (third.y() - first.y())
                - (second.y() - first.y()) * (third.x() - first.x());
    }

    private static double distance(final Point2D first,
            final Point2D second) {
        return Math.hypot(first.x() - second.x(),
                first.y() - second.y());
    }

    private static void update(final MessageDigest digest,
            final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES)
                .putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static void update(final MessageDigest digest,
            final long value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }

    private static void update(final MessageDigest digest,
            final double value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(
                Double.doubleToLongBits(value == 0 ? 0 : value)).array());
    }

    private record Suggested(
            BoundaryFitSample atlas,
            BoundaryFitSample tissue,
            double score,
            double angle,
            boolean reliable) {
    }

    private record MonotonicSelection(
            List<Integer> tissueIndices,
            double totalScore) {

        private MonotonicSelection {
            tissueIndices = List.copyOf(tissueIndices);
        }
    }
}
