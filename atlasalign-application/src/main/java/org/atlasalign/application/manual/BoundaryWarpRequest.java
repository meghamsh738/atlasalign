package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.LinkedHashMap;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;

/** Immutable request for one manual outer-border deformation preview. */
public record BoundaryWarpRequest(
        long contentRevision,
        ManualHemisphereWarp2D.AtlasSide targetSide,
        AtlasOrientation orientation,
        ReviewSectionMode sectionMode,
        List<BoundaryFitSample> atlasBoundary,
        List<BoundaryFitSample> tissueBoundary,
        List<BoundaryFitMatch> matches,
        List<BoundaryWarpBaselinePoint> baselinePoints,
        List<ManualWarpControl> priorControls,
        Optional<ManualHemisphereWarp2D> priorWarp,
        ManualHemisphereWarp2D.MidlineSegment mappedAtlasMidline,
        int previewWidth,
        int previewHeight,
        ManualWarpPrecondition precondition,
        String sourceHash,
        String atlasHash,
        List<BoundaryExteriorArc> exteriorArcs,
        Map<String, String> matchArcIds) {

    public BoundaryWarpRequest {
        if (contentRevision < 0 || previewWidth <= 1 || previewHeight <= 1) {
            throw new IllegalArgumentException(
                    "Manual boundary-warp request geometry is invalid");
        }
        targetSide = Objects.requireNonNull(targetSide, "targetSide");
        orientation = Objects.requireNonNull(orientation, "orientation");
        if (!orientation.confirmed()) {
            throw new IllegalArgumentException(
                    "Manual boundary warp requires confirmed orientation");
        }
        sectionMode = Objects.requireNonNull(sectionMode, "sectionMode");
        atlasBoundary = List.copyOf(Objects.requireNonNull(
                atlasBoundary, "atlasBoundary"));
        exteriorArcs = List.copyOf(Objects.requireNonNull(
                exteriorArcs, "exteriorArcs"));
        if (exteriorArcs.isEmpty()) {
            throw new IllegalArgumentException(
                    "A manual boundary request requires at least one exterior arc");
        }
        final HashSet<String> arcIdentifiers = new HashSet<>();
        if (exteriorArcs.stream().anyMatch(arc -> arc == null
                || !arcIdentifiers.add(arc.id()))) {
            throw new IllegalArgumentException(
                    "Exterior arcs require unique non-null ids");
        }
        if (!matchesLegacyFlat(atlasBoundary, exteriorArcs)) {
            throw new IllegalArgumentException(
                    "The flat atlas boundary must preserve the ordered exterior arc samples");
        }
        tissueBoundary = List.copyOf(Objects.requireNonNull(
                tissueBoundary, "tissueBoundary"));
        matches = List.copyOf(Objects.requireNonNull(matches, "matches"));
        baselinePoints = List.copyOf(Objects.requireNonNull(
                baselinePoints, "baselinePoints"));
        priorControls = List.copyOf(Objects.requireNonNull(
                priorControls, "priorControls"));
        priorWarp = Objects.requireNonNull(priorWarp, "priorWarp");
        mappedAtlasMidline = Objects.requireNonNull(
                mappedAtlasMidline, "mappedAtlasMidline");
        precondition = Objects.requireNonNull(precondition, "precondition");
        sourceHash = requireHash(sourceHash, "sourceHash");
        atlasHash = requireHash(atlasHash, "atlasHash");
        final HashSet<String> identifiers = new HashSet<>();
        if (matches.size() > 48 || matches.stream().anyMatch(match ->
                match == null || !identifiers.add(match.id()))) {
            throw new IllegalArgumentException(
                    "Manual boundary pairs require unique ids and have a maximum of 48 per side");
        }
        final HashSet<String> baselineMatchIds = new HashSet<>();
        final HashSet<String> baselineControlIds = new HashSet<>();
        if (baselinePoints.size() != matches.size()
                || baselinePoints.stream().anyMatch(point -> point == null
                        || !baselineMatchIds.add(point.matchId())
                        || !baselineControlIds.add(point.controlId()))
                || !baselineMatchIds.equals(identifiers)) {
            throw new IllegalArgumentException(
                    "Every boundary match requires one unique immutable baseline control");
        }
        final boolean priorMismatch = priorWarp.isPresent()
                ? !priorWarp.orElseThrow().controls().equals(priorControls)
                : !priorControls.isEmpty();
        if (priorMismatch) {
            throw new IllegalArgumentException(
                    "Prior manual-warp controls must exactly match the prior field");
        }
        matchArcIds = Map.copyOf(Objects.requireNonNull(
                matchArcIds, "matchArcIds"));
        final HashSet<String> mappedMatchIds = new HashSet<>();
        if (matchArcIds.size() != matches.size()
                || matchArcIds.entrySet().stream().anyMatch(entry ->
                        entry.getKey() == null || entry.getValue() == null
                                || !identifiers.contains(entry.getKey())
                                || !arcIdentifiers.contains(entry.getValue())
                                || !mappedMatchIds.add(entry.getKey()))) {
            throw new IllegalArgumentException(
                    "Every boundary match must map to exactly one known exterior arc");
        }
    }

    /** Compatibility constructor for the historical flat-boundary shape. */
    public BoundaryWarpRequest(
            final long contentRevision,
            final ManualHemisphereWarp2D.AtlasSide targetSide,
            final AtlasOrientation orientation,
            final ReviewSectionMode sectionMode,
            final List<BoundaryFitSample> atlasBoundary,
            final List<BoundaryFitSample> tissueBoundary,
            final List<BoundaryFitMatch> matches,
            final List<BoundaryWarpBaselinePoint> baselinePoints,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp,
            final ManualHemisphereWarp2D.MidlineSegment mappedAtlasMidline,
            final int previewWidth,
            final int previewHeight,
            final ManualWarpPrecondition precondition,
            final String sourceHash,
            final String atlasHash) {
        this(contentRevision, targetSide, orientation, sectionMode,
                atlasBoundary, tissueBoundary, matches, baselinePoints,
                priorControls, priorWarp, mappedAtlasMidline, previewWidth,
                previewHeight, precondition, sourceHash, atlasHash,
                List.of(BoundaryExteriorArc.fromLegacy(atlasBoundary)),
                legacyMatchArcIds(matches));
    }

    /** Explicit-topology constructor that assigns each supplied match once. */
    public BoundaryWarpRequest(
            final long contentRevision,
            final ManualHemisphereWarp2D.AtlasSide targetSide,
            final AtlasOrientation orientation,
            final ReviewSectionMode sectionMode,
            final List<BoundaryFitSample> atlasBoundary,
            final List<BoundaryFitSample> tissueBoundary,
            final List<BoundaryFitMatch> matches,
            final List<BoundaryWarpBaselinePoint> baselinePoints,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp,
            final ManualHemisphereWarp2D.MidlineSegment mappedAtlasMidline,
            final int previewWidth,
            final int previewHeight,
            final ManualWarpPrecondition precondition,
            final String sourceHash,
            final String atlasHash,
            final List<BoundaryExteriorArc> exteriorArcs) {
        this(contentRevision, targetSide, orientation, sectionMode,
                atlasBoundary, tissueBoundary, matches, baselinePoints,
                priorControls, priorWarp, mappedAtlasMidline, previewWidth,
                previewHeight, precondition, sourceHash, atlasHash,
                exteriorArcs, assignMatchArcIds(matches, baselinePoints,
                        exteriorArcs, Map.of()));
    }

    /** Compatibility constructor that derives an installed-field baseline. */
    public BoundaryWarpRequest(
            final long contentRevision,
            final ManualHemisphereWarp2D.AtlasSide targetSide,
            final AtlasOrientation orientation,
            final ReviewSectionMode sectionMode,
            final List<BoundaryFitSample> atlasBoundary,
            final List<BoundaryFitSample> tissueBoundary,
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp,
            final ManualHemisphereWarp2D.MidlineSegment mappedAtlasMidline,
            final int previewWidth,
            final int previewHeight,
            final ManualWarpPrecondition precondition,
            final String sourceHash,
            final String atlasHash) {
        this(contentRevision, targetSide, orientation, sectionMode,
                atlasBoundary, tissueBoundary, matches,
                deriveBaseline(targetSide, matches, priorControls, priorWarp),
                priorControls, priorWarp, mappedAtlasMidline,
                previewWidth, previewHeight, precondition, sourceHash,
                atlasHash,
                List.of(BoundaryExteriorArc.fromLegacy(atlasBoundary)),
                legacyMatchArcIds(matches));
    }

    /** Compatibility constructor with generated baselines and explicit topology. */
    public BoundaryWarpRequest(
            final long contentRevision,
            final ManualHemisphereWarp2D.AtlasSide targetSide,
            final AtlasOrientation orientation,
            final ReviewSectionMode sectionMode,
            final List<BoundaryFitSample> atlasBoundary,
            final List<BoundaryFitSample> tissueBoundary,
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp,
            final ManualHemisphereWarp2D.MidlineSegment mappedAtlasMidline,
            final int previewWidth,
            final int previewHeight,
            final ManualWarpPrecondition precondition,
            final String sourceHash,
            final String atlasHash,
            final List<BoundaryExteriorArc> exteriorArcs) {
        this(contentRevision, targetSide, orientation, sectionMode,
                atlasBoundary, tissueBoundary, matches,
                deriveBaseline(targetSide, matches, priorControls, priorWarp),
                priorControls, priorWarp, mappedAtlasMidline, previewWidth,
                previewHeight, precondition, sourceHash, atlasHash,
                exteriorArcs,
                assignMatchArcIds(matches,
                        deriveBaseline(targetSide, matches, priorControls,
                                priorWarp),
                        exteriorArcs, Map.of()));
    }

    public BoundaryWarpRequest withMatches(
            final List<BoundaryFitMatch> nextMatches) {
        final List<BoundaryFitMatch> checkedMatches = List.copyOf(
                Objects.requireNonNull(nextMatches, "nextMatches"));
        final List<BoundaryWarpBaselinePoint> nextBaseline =
                matches.isEmpty()
                        ? deriveBaseline(targetSide, checkedMatches,
                                priorControls, priorWarp)
                        : rebaseBaseline(matches, baselinePoints,
                                checkedMatches, targetSide, priorWarp);
        return withMatchesAndBaseline(checkedMatches, nextBaseline);
    }

    /** Replaces editable pairs and their explicit exterior-arc assignments. */
    public BoundaryWarpRequest withMatchesAndArcAssignments(
            final List<BoundaryFitMatch> nextMatches,
            final Map<String, String> nextMatchArcIds) {
        final List<BoundaryFitMatch> checkedMatches = List.copyOf(
                Objects.requireNonNull(nextMatches, "nextMatches"));
        final List<BoundaryWarpBaselinePoint> nextBaseline = matches.isEmpty()
                ? deriveBaseline(targetSide, checkedMatches, priorControls, priorWarp)
                : rebaseBaseline(matches, baselinePoints, checkedMatches,
                        targetSide, priorWarp);
        return withMatchesArcIdsAndBaseline(checkedMatches,
                nextMatchArcIds, nextBaseline);
    }

    /**
     * Replaces editable pairs while carrying an explicit, already audited
     * installed baseline. This is used after a partial safe step so the next
     * interpolation starts from the exact controls that were just installed,
     * not from resampled atlas exterior points.
     */
    public BoundaryWarpRequest withMatchesAndBaseline(
            final List<BoundaryFitMatch> nextMatches,
            final List<BoundaryWarpBaselinePoint> nextBaselinePoints) {
        return withMatchesArcIdsAndBaseline(nextMatches,
                assignMatchArcIds(nextMatches, nextBaselinePoints,
                        exteriorArcs, matchArcIds), nextBaselinePoints);
    }

    /** Replaces editable pairs while explicitly preserving their arc assignment. */
    public BoundaryWarpRequest withMatchesArcIdsAndBaseline(
            final List<BoundaryFitMatch> nextMatches,
            final Map<String, String> nextMatchArcIds,
            final List<BoundaryWarpBaselinePoint> nextBaselinePoints) {
        return new BoundaryWarpRequest(contentRevision, targetSide,
                orientation, sectionMode, atlasBoundary, tissueBoundary,
                nextMatches, nextBaselinePoints,
                priorControls, priorWarp, mappedAtlasMidline,
                previewWidth, previewHeight, precondition, sourceHash,
                atlasHash, exteriorArcs, nextMatchArcIds);
    }

    /** Returns the atlas arc explicitly assigned to one editable match. */
    public BoundaryExteriorArc exteriorArcFor(final String matchId) {
        final String arcId = Objects.requireNonNull(matchArcIds.get(matchId),
                "Unknown exterior arc assignment for match: " + matchId);
        return exteriorArcs.stream().filter(arc -> arc.id().equals(arcId))
                .findFirst().orElseThrow();
    }

    public BoundaryWarpBaselinePoint baselineFor(final String matchId) {
        return baselinePoints.stream().filter(point -> point.matchId()
                .equals(matchId)).findFirst().orElseThrow(() ->
                new IllegalArgumentException(
                        "Unknown boundary baseline: " + matchId));
    }

    private static List<BoundaryWarpBaselinePoint> deriveBaseline(
            final ManualHemisphereWarp2D.AtlasSide side,
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp) {
        final List<BoundaryFitMatch> checkedMatches = List.copyOf(
                Objects.requireNonNull(matches, "matches"));
        final List<ManualWarpControl> installed = Objects.requireNonNull(
                priorControls, "priorControls").stream()
                .filter(control -> control.atlasSide() == side
                        && control.groupId().equals(
                                BoundaryWarpSolver.GROUP_ID))
                .sorted(Comparator.comparing(ManualWarpControl::id))
                .toList();
        final List<BoundaryWarpBaselinePoint> result = new ArrayList<>(checkedMatches.size());
        final HashSet<String> used = new HashSet<>();
        for (int index = 0; index < checkedMatches.size(); index++) {
            final BoundaryFitMatch match = checkedMatches.get(index);
            final String suffix = "-" + Integer.toUnsignedString(match.id().hashCode(), 16);
            final Optional<ManualWarpControl> byId = installed.stream()
                    .filter(control -> control.id().endsWith(suffix)
                            && !used.contains(control.id())).findFirst();
            final Optional<ManualWarpControl> byPosition = installed.stream()
                    .filter(control -> !used.contains(control.id())
                            && control.targetPoint().equals(match.atlasPreviewPoint())).findFirst();
            final Optional<ManualWarpControl> corresponding = byPosition.isPresent()
                    ? byPosition : byId;
            if (corresponding.isPresent()) {
                final ManualWarpControl control = corresponding.orElseThrow();
                used.add(control.id());
                result.add(new BoundaryWarpBaselinePoint(match.id(), control.id(),
                        control.sourcePoint(), control.targetPoint()));
            } else if (!installed.isEmpty() && match.included()) {
                throw new ManualWarpException(ManualWarpFailureKind.INVALID_CONTROL,
                        "Re-suggest Border points at the applied density to preserve the existing warp.",
                        "No installed Border control corresponds to " + match.id());
            } else {
                result.add(derivedPoint(side, match, index, priorWarp));
            }
        }
        return List.copyOf(result);
    }

    private static List<BoundaryWarpBaselinePoint> rebaseBaseline(
            final List<BoundaryFitMatch> priorMatches,
            final List<BoundaryWarpBaselinePoint> priorBaseline,
            final List<BoundaryFitMatch> nextMatches,
            final ManualHemisphereWarp2D.AtlasSide side,
            final Optional<ManualHemisphereWarp2D> priorWarp) {
        final Map<String, BoundaryFitMatch> matchesById = new HashMap<>();
        priorMatches.forEach(match -> matchesById.put(match.id(), match));
        final Map<String, BoundaryWarpBaselinePoint> baselineById =
                new HashMap<>();
        priorBaseline.forEach(point -> baselineById.put(
                point.matchId(), point));
        final List<BoundaryWarpBaselinePoint> result = new ArrayList<>(
                nextMatches.size());
        for (int index = 0; index < nextMatches.size(); index++) {
            final BoundaryFitMatch next = nextMatches.get(index);
            final BoundaryFitMatch prior = matchesById.get(next.id());
            final BoundaryWarpBaselinePoint baseline = baselineById.get(
                    next.id());
            if (prior != null && baseline != null
                    && prior.atlasPreviewPoint().equals(
                            next.atlasPreviewPoint())) {
                result.add(baseline);
            } else {
                result.add(derivedPoint(side, next, index, priorWarp));
            }
        }
        return List.copyOf(result);
    }

    private static BoundaryWarpBaselinePoint derivedPoint(
            final ManualHemisphereWarp2D.AtlasSide side,
            final BoundaryFitMatch match,
            final int index,
            final Optional<ManualHemisphereWarp2D> priorWarp) {
        final Point2D target = match.atlasPreviewPoint();
        final Point2D source = priorWarp
                .filter(warp -> warp.hasControls(side))
                .map(warp -> warp.inverse(side, target))
                .orElse(target);
        final Point2D installedTarget = priorWarp
                .filter(warp -> warp.hasControls(side))
                .map(warp -> warp.apply(side, source))
                .orElse(target);
        final String controlId = String.format(Locale.ROOT,
                "outer-boundary-%s-draft-%02d-%s",
                side.name().toLowerCase(Locale.ROOT), index + 1,
                Integer.toUnsignedString(match.id().hashCode(), 16));
        return new BoundaryWarpBaselinePoint(match.id(), controlId,
                source, installedTarget);
    }

    private static Map<String, String> legacyMatchArcIds(
            final List<BoundaryFitMatch> matches) {
        final Map<String, String> result = new LinkedHashMap<>();
        for (final BoundaryFitMatch match : Objects.requireNonNull(matches,
                "matches")) {
            if (match == null || result.put(match.id(), "legacy-exterior") != null) {
                throw new IllegalArgumentException(
                        "Boundary matches require unique ids before arc assignment");
            }
        }
        return Map.copyOf(result);
    }

    private static Map<String, String> assignMatchArcIds(
            final List<BoundaryFitMatch> matches,
            final List<BoundaryWarpBaselinePoint> baselines,
            final List<BoundaryExteriorArc> arcs,
            final Map<String, String> preserved) {
        final Map<String, BoundaryWarpBaselinePoint> byMatch = new HashMap<>();
        for (final BoundaryWarpBaselinePoint baseline : Objects.requireNonNull(
                baselines, "baselines")) {
            byMatch.put(baseline.matchId(), baseline);
        }
        final Map<String, String> result = new LinkedHashMap<>();
        for (final BoundaryFitMatch match : Objects.requireNonNull(matches,
                "matches")) {
            final String previous = preserved.get(match.id());
            if (previous != null && arcs.stream().anyMatch(
                    arc -> arc.id().equals(previous))) {
                result.put(match.id(), previous);
                continue;
            }
            final BoundaryWarpBaselinePoint baseline = byMatch.get(match.id());
            final Point2D anchor = baseline == null
                    ? match.atlasPreviewPoint() : baseline.targetPoint();
            result.put(match.id(), nearestArcId(anchor, arcs));
        }
        return Map.copyOf(result);
    }

    private static String nearestArcId(
            final Point2D point, final List<BoundaryExteriorArc> arcs) {
        if (arcs.isEmpty()) {
            throw new IllegalArgumentException(
                    "A boundary match cannot be assigned without an exterior arc");
        }
        double best = Double.POSITIVE_INFINITY;
        String selected = null;
        boolean tied = false;
        for (final BoundaryExteriorArc arc : arcs) {
            final double distance = arc.project(point).residual();
            if (distance < best - 1e-7) {
                best = distance;
                selected = arc.id();
                tied = false;
            } else if (Math.abs(distance - best) <= 1e-7) {
                tied = true;
            }
        }
        if (tied) {
            throw new IllegalArgumentException(
                    "Boundary match lies equally close to multiple exterior arcs; assign its arc explicitly");
        }
        return Objects.requireNonNull(selected);
    }

    private static boolean matchesLegacyFlat(
            final List<BoundaryFitSample> flat,
            final List<BoundaryExteriorArc> arcs) {
        final List<BoundaryFitSample> flattened = arcs.stream()
                .flatMap(arc -> arc.samples().stream()).toList();
        if (flat.equals(flattened)) {
            return true;
        }
        if (arcs.size() == 1 && arcs.get(0).closed()
                && !flattened.isEmpty()) {
            final List<BoundaryFitSample> withClosure = new ArrayList<>(flattened);
            withClosure.add(flattened.get(0));
            return flat.equals(withClosure);
        }
        return false;
    }

    private static String requireHash(final String value,
            final String label) {
        final String checked = Objects.requireNonNull(value, label);
        if (!checked.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    label + " must be a lowercase SHA-256");
        }
        return checked;
    }
}
