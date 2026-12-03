package org.atlasalign.plugin.review;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.ReviewedTissueSupport;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.manual.BoundaryFitAnchor;
import org.atlasalign.application.manual.BoundaryFitDraft;
import org.atlasalign.application.manual.BoundaryFitMatch;
import org.atlasalign.application.manual.BoundaryFitModel;
import org.atlasalign.application.manual.BoundaryFitRequest;
import org.atlasalign.application.manual.BoundaryFitSample;
import org.atlasalign.application.manual.BoundaryFitSolver;
import org.atlasalign.application.manual.BoundaryExteriorArc;
import org.atlasalign.application.manual.BoundaryWarpRequest;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.application.manual.RetainedExterior;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.Point2D;

/** Builds one immutable off-thread boundary-fit request from verified state. */
final class BoundaryFitRequestFactory {

    private static final int MAXIMUM_SAMPLES_PER_BOUNDARY = 2_048;
    private static final int FULL_ANCHORS_PER_SIDE = 4;
    private static final int SINGLE_SIDE_ANCHORS = 6;

    private BoundaryFitRequestFactory() {
    }

    static BoundaryFitRequest create(
            final AlignmentReviewState state,
            final AtlasCoronalPlane plane,
            final BoundaryFitModel model,
            final ManualHemisphereWarp2D.AtlasSide activeSide,
            final List<BoundaryFitMatch> matches) {
        final var content = state.content();
        if (content.hemisphereWarp().isPresent()
                || content.localWarp().isPresent()) {
            throw new IllegalStateException(
                    "Clear warp or Undo local changes before fitting the whole atlas.");
        }
        if (content.outlineWarp().isPresent()) {
            throw new IllegalStateException(
                    "Assisted boundary placement is unavailable for legacy outline snapshots.");
        }
        if (!content.orientation().confirmed()) {
            throw new IllegalStateException(
                    "Confirm Direct or Reflected orientation before matching border points.");
        }
        final ReviewedTissueSupport support = content
                .reviewedTissueSupport().orElseThrow(() ->
                new IllegalStateException(
                        "Re-suggest or edit the tissue crop before fitting its border."));
        final ReviewSectionMode sectionMode = content.reviewSectionMode();
        final Optional<ManualHemisphereWarp2D.AtlasSide> targetSide;
        if (sectionMode == ReviewSectionMode.DISJOINED) {
            targetSide = Optional.of(activeSide);
        } else {
            targetSide = Optional.empty();
        }
        final Optional<ManualHemisphereWarp2D.AtlasSide> sampleSide;
        if (sectionMode == ReviewSectionMode.HALF) {
            sampleSide = Optional.of(HalfFitSideSuggestion.atlasSideFor(
                    state.basis().proposal().geometry().geometry(),
                    content.orientation(), content.observedHemisphere())
                    .orElseThrow(() -> new IllegalStateException(
                            "Choose the visible anatomical left or right side, or adjust Setup so the half is clear.")));
        } else if (sectionMode == ReviewSectionMode.DISJOINED) {
            sampleSide = Optional.of(activeSide);
        } else {
            sampleSide = Optional.empty();
        }
        final List<BoundaryFitSample> atlas = atlasExterior(
                state, plane, sampleSide);
        List<BoundaryFitSample> tissue = tissueExterior(support);
        if (sectionMode == ReviewSectionMode.HALF) {
            tissue = excludeProbableHalfCutEdge(tissue,
                    content.observedHemisphere(), content.orientation(),
                    state.basis().proposal().geometry().geometry());
        }
        /*
         * The fitted source coordinates live after the reviewer's explicit
         * Direct/Reflected choice. Keeping reflection outside this positive-
         * determinant placement lets the absolute fit replace proposal shear
         * without mistaking the chosen parity for a fitted reflection.
         */
        AffineTransform2D currentOrientedAtlasToPreview = state.basis()
                .proposal().affine()
                .andThen(content.manualPreviewAdjustment())
                .andThen(content.postOutlinePreviewAdjustment());
        if (targetSide.isPresent()) {
            currentOrientedAtlasToPreview =
                    currentOrientedAtlasToPreview.andThen(
                    content.manualSidePlacement().transform(
                            targetSide.orElseThrow()));
        }
        final double axisRadians = Math.atan2(
                currentOrientedAtlasToPreview.m10(),
                currentOrientedAtlasToPreview.m00());
        return new BoundaryFitRequest(
                state.contentRevision(), model, sectionMode, targetSide,
                atlas, tissue, matches, currentOrientedAtlasToPreview,
                axisRadians, support.width(), support.height(),
                ManualWarpPrecondition.planeSha256(
                        state.basis(), content),
                placementSha256(content.manualPreviewAdjustment(),
                        content.manualSidePlacement().atlasLeft(),
                        content.manualSidePlacement().atlasRight()),
                support.contentSha256(),
                state.basis().sourceSnapshot().pixelSha256(),
                state.basis().atlas().identitySha256());
    }

    /**
     * Creates numbered atlas-only anchors for guided reviewer matching.
     * No tissue correspondence is inferred automatically.
     */
    static BoundaryFitDraft createGuidedDraft(
            final AlignmentReviewState state,
            final AtlasCoronalPlane plane,
            final BoundaryFitModel model,
            final ManualHemisphereWarp2D.AtlasSide activeSide) {
        final BoundaryFitRequest request = create(
                state, plane, model, activeSide, List.of());
        final List<BoundaryFitSample> anchorSamples = new ArrayList<>();
        if (request.sectionMode() == ReviewSectionMode.FULL) {
            anchorSamples.addAll(evenlySpacedAvailable(
                    atlasExterior(state, plane, Optional.of(
                            ManualHemisphereWarp2D.AtlasSide.LEFT)),
                    FULL_ANCHORS_PER_SIDE));
            anchorSamples.addAll(evenlySpacedAvailable(
                    atlasExterior(state, plane, Optional.of(
                            ManualHemisphereWarp2D.AtlasSide.RIGHT)),
                    FULL_ANCHORS_PER_SIDE));
        } else {
            anchorSamples.addAll(evenlySpacedAvailable(
                    request.atlasBoundary(), SINGLE_SIDE_ANCHORS));
        }
        if (anchorSamples.size() < BoundaryFitSolver.MINIMUM_INCLUDED_MATCHES) {
            anchorSamples.clear();
            anchorSamples.addAll(evenlySpacedAvailable(
                    request.atlasBoundary(), Math.min(
                            SINGLE_SIDE_ANCHORS,
                            request.atlasBoundary().size())));
        }
        if (anchorSamples.size() < BoundaryFitSolver.MINIMUM_INCLUDED_MATCHES) {
            throw new IllegalStateException(
                    "The current atlas plane has fewer than four usable exterior points. Choose a nearby plane or place it manually.");
        }
        final List<BoundaryFitAnchor> anchors = new ArrayList<>();
        for (int index = 0; index < anchorSamples.size(); index++) {
            final Point2D previewPoint = anchorSamples.get(index).point();
            final Point2D planePoint = rawAtlasPlanePoint(
                    state, request.targetSide(), previewPoint);
            anchors.add(new BoundaryFitAnchor(String.format(
                    java.util.Locale.ROOT, "boundary-anchor-%02d",
                    index + 1), index + 1,
                    directionalLabel(planePoint, plane.height()),
                    planePoint, previewPoint, Optional.empty(), true));
        }
        return new BoundaryFitDraft(request, anchors,
                Optional.of(anchors.get(0).id()));
    }

    /**
     * Recovers the verified raw atlas-plane coordinate used by the separate
     * atlas reference pane. The coarse solver deliberately works after the
     * reviewer's Direct/Reflected choice, but pane drawing and hit-testing
     * must stay in the unreflected pixels of the verified atlas plane.
     */
    static Point2D rawAtlasPlanePoint(
            final AlignmentReviewState state,
            final Optional<ManualHemisphereWarp2D.AtlasSide> targetSide,
            final Point2D previewPoint) {
        final var content = state.content();
        if (content.outlineWarp().isPresent()
                || content.hemisphereWarp().isPresent()
                || content.localWarp().isPresent()) {
            throw new IllegalStateException(
                    "Raw boundary-fit coordinates require an undeformed atlas");
        }
        Point2D current = java.util.Objects.requireNonNull(
                previewPoint, "previewPoint");
        if (targetSide.isPresent()) {
            current = content.manualSidePlacement().transform(
                    targetSide.orElseThrow()).inverse().apply(current);
        }
        current = content.postOutlinePreviewAdjustment().inverse()
                .apply(current);
        return state.preOutlineAtlasToPreview().inverse().apply(current);
    }

    /** Maps a raw atlas-pane point through the explicitly selected parity. */
    static Point2D mappedAtlasPreviewPoint(
            final AlignmentReviewState state,
            final Optional<ManualHemisphereWarp2D.AtlasSide> targetSide,
            final Point2D atlasPlanePoint) {
        final var content = state.content();
        if (content.outlineWarp().isPresent()
                || content.hemisphereWarp().isPresent()
                || content.localWarp().isPresent()) {
            throw new IllegalStateException(
                    "Boundary-fit pane mapping requires an undeformed atlas");
        }
        Point2D current = state.preOutlineAtlasToPreview().apply(
                java.util.Objects.requireNonNull(
                        atlasPlanePoint, "atlasPlanePoint"));
        current = content.postOutlinePreviewAdjustment().apply(current);
        if (targetSide.isPresent()) {
            current = content.manualSidePlacement().apply(
                    targetSide.orElseThrow(), current);
        }
        return current;
    }

    private static String directionalLabel(
            final Point2D planePoint,
            final int planeHeight) {
        final double fraction = Math.max(0, Math.min(0.999999,
                planePoint.y() / Math.max(1.0, planeHeight)));
        final String[] labels = {
            "dorsal", "dorsolateral", "upper lateral",
            "lower lateral", "ventrolateral", "ventral"
        };
        return labels[Math.min(labels.length - 1,
                (int) Math.floor(fraction * labels.length))];
    }

    private static List<BoundaryFitSample> evenlySpacedAvailable(
            final List<BoundaryFitSample> samples,
            final int count) {
        if (samples.isEmpty() || count <= 0) {
            return List.of();
        }
        final int actualCount = Math.min(count, samples.size());
        final List<BoundaryFitSample> selected = new ArrayList<>(actualCount);
        for (int index = 0; index < actualCount; index++) {
            selected.add(samples.get((int) ((2L * index + 1)
                    * samples.size() / (2L * actualCount))));
        }
        return List.copyOf(selected);
    }

    /**
     * Builds an empty manual-border draft from the currently displayed atlas
     * exterior. Unlike coarse fitting, an existing hemisphere field is
     * allowed because applying the draft replaces only its border group.
     */
    static BoundaryWarpRequest createBoundaryWarp(
            final AlignmentReviewState state,
            final AtlasCoronalPlane plane,
            final ManualHemisphereWarp2D.AtlasSide activeSide,
            final List<BoundaryFitMatch> matches) {
        final var content = state.content();
        if (content.localWarp().isPresent()) {
            throw new IllegalStateException(
                    "Clear the legacy generic local warp before pairing atlas and tissue borders.");
        }
        if (content.outlineWarp().isPresent()) {
            throw new IllegalStateException(
                    "Manual border pairing is unavailable for legacy exact-outline snapshots.");
        }
        if (!content.orientation().confirmed()) {
            throw new IllegalStateException(
                    "Confirm Direct or Reflected orientation before pairing borders.");
        }
        final ReviewedTissueSupport support = content
                .reviewedTissueSupport().orElseThrow(() ->
                new IllegalStateException(
                        "Re-suggest or edit the tissue crop before pairing its border."));
        final ReviewSectionMode sectionMode = content.reviewSectionMode();
        final List<BoundaryExteriorArc> exteriorArcs = atlasExteriorArcs(
                state, plane, activeSide);
        final List<BoundaryFitSample> atlas = exteriorArcs.stream()
                .flatMap(arc -> arc.samples().stream()).toList();
        final List<BoundaryFitSample> tissue = strictTissueExterior(support, atlas);
        final double middle =
                (state.basis().atlas().atlasPlaneWidth() - 1.0) * 0.5;
        final double lastY =
                state.basis().atlas().atlasPlaneHeight() - 1.0;
        final ManualHemisphereWarp2D.MidlineSegment midline =
                new ManualHemisphereWarp2D.MidlineSegment(
                        state.mapAtlasBeforeHemisphereWarp(
                                new Point2D(middle, 0)),
                        state.mapAtlasBeforeHemisphereWarp(
                                new Point2D(middle, lastY)));
        return new BoundaryWarpRequest(
                state.contentRevision(), activeSide, content.orientation(),
                sectionMode, atlas, tissue, matches,
                content.hemisphereWarp().map(
                        ManualHemisphereWarp2D::controls).orElse(List.of()),
                content.hemisphereWarp(), midline,
                support.width(), support.height(),
                ManualWarpPrecondition.capture(state),
                state.basis().sourceSnapshot().pixelSha256(),
                state.basis().atlas().identitySha256(), exteriorArcs);
    }

    private static List<BoundaryFitSample> atlasExterior(
            final AlignmentReviewState state,
            final AtlasCoronalPlane plane,
            final Optional<ManualHemisphereWarp2D.AtlasSide> selectedSide) {
        final int width = plane.width();
        final int height = plane.height();
        final int[] labels = plane.annotationId();
        final boolean[] exteriorBackground = exteriorBackground(
                width, height, labels);
        final boolean[] medialSeam = medialSeamBoundary(
                width, height, labels);
        final double middle = (width - 1.0) * 0.5;
        final List<RawSample> raw = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (labels[y * width + x] == 0) {
                    continue;
                }
                if (medialSeam[y * width + x]) {
                    continue;
                }
                final ManualHemisphereWarp2D.AtlasSide side = x < middle
                        ? ManualHemisphereWarp2D.AtlasSide.LEFT
                        : ManualHemisphereWarp2D.AtlasSide.RIGHT;
                if (selectedSide.isPresent()
                        && selectedSide.orElseThrow() != side) {
                    continue;
                }
                double normalX = 0;
                double normalY = 0;
                if (isExterior(width, height, exteriorBackground,
                        x - 1, y)) {
                    normalX -= 1;
                }
                if (isExterior(width, height, exteriorBackground,
                        x + 1, y)) {
                    normalX += 1;
                }
                if (isExterior(width, height, exteriorBackground,
                        x, y - 1)) {
                    normalY -= 1;
                }
                if (isExterior(width, height, exteriorBackground,
                        x, y + 1)) {
                    normalY += 1;
                }
                if (normalX == 0 && normalY == 0) {
                    continue;
                }
                raw.add(new RawSample(new Point2D(x, y),
                        new Point2D(normalX, normalY)));
            }
        }
        final List<BoundaryFitSample> mapped = new ArrayList<>();
        for (final RawSample sample : downsample(raw,
                MAXIMUM_SAMPLES_PER_BOUNDARY)) {
            final Point2D point = state.mapAtlasBeforeHemisphereWarp(sample.point());
            final Point2D mappedX = state.mapAtlasBeforeHemisphereWarp(
                    new Point2D(sample.point().x() + 1, sample.point().y()));
            final Point2D mappedY = state.mapAtlasBeforeHemisphereWarp(
                    new Point2D(sample.point().x(), sample.point().y() + 1));
            final double m00 = mappedX.x() - point.x();
            final double m10 = mappedX.y() - point.y();
            final double m01 = mappedY.x() - point.x();
            final double m11 = mappedY.y() - point.y();
            final double determinant = m00 * m11 - m01 * m10;
            if (!Double.isFinite(determinant)
                    || Math.abs(determinant) < 1e-12) {
                continue;
            }
            mapped.add(new BoundaryFitSample(point, new Point2D(
                    (m11 * sample.normal().x()
                            - m10 * sample.normal().y()) / determinant,
                    (-m01 * sample.normal().x()
                            + m00 * sample.normal().y()) / determinant)));
        }
        return sortAroundCentroid(mapped);
    }

    /** Builds every ordered, connected piece of the selected side's exterior. */
    static List<BoundaryExteriorArc> atlasExteriorArcs(
            final AlignmentReviewState state,
            final AtlasCoronalPlane plane,
            final ManualHemisphereWarp2D.AtlasSide selectedSide) {
        final int width = plane.width();
        final int height = plane.height();
        final int[] labels = plane.annotationId();
        final boolean[] exterior = exteriorBackground(width, height, labels);
        final List<RawExteriorArc> rawArcs = orderedExteriorArcs(
                width, height, labels, exterior, selectedSide);
        final List<BoundaryExteriorArc> result = new ArrayList<>(rawArcs.size());
        final Map<String, Integer> identifiers = new HashMap<>();
        for (final RawExteriorArc rawArc : rawArcs) {
            final RawSample first = rawArc.samples().get(0);
            final String stem = String.format(
                    java.util.Locale.ROOT,
                    "atlas-exterior-%s-%d-%d-%d-%d",
                    selectedSide.name().toLowerCase(java.util.Locale.ROOT),
                    Math.round(first.point().x()), Math.round(first.point().y()),
                    Math.round(first.normal().x()), Math.round(first.normal().y()));
            final int occurrence = identifiers.merge(stem, 1, Integer::sum);
            final String id = occurrence == 1 ? stem : stem + "-" + occurrence;
            result.add(mapExteriorArc(state, selectedSide, rawArc, id));
        }
        if (result.isEmpty()) {
            throw new IllegalStateException(
                    "The selected atlas side has no traceable exterior border.");
        }
        return List.copyOf(result);
    }

    /** Same complete exterior topology as Border, in the side mesh's source space. */
    static List<RetainedExterior.Path> interiorExteriorPaths(
            final AlignmentReviewState state, final AtlasCoronalPlane plane,
            final List<ManualHemisphereWarp2D.AtlasSide> sides) {
        final int[] labels = plane.annotationId();
        final boolean[] exterior = exteriorBackground(plane.width(), plane.height(), labels);
        final List<RetainedExterior.Path> result = new ArrayList<>();
        for (var side : sides) {
            final List<RawExteriorArc> arcs = orderedExteriorArcs(
                    plane.width(), plane.height(), labels, exterior, side);
            if (arcs.isEmpty())
                throw new IllegalStateException("The required atlas side " + side + " has no exterior to lock.");
            for (var arc : arcs) {
                final List<Point2D> global = arc.samples().stream().map(RawSample::point)
                        .map(state.preOutlineAtlasToPreview()::apply).toList();
                final List<Point2D> outlined = state.content().outlineWarp()
                        .map(warp -> warp instanceof org.atlasalign.application.manual.BoundaryAuthoritativeTransform2D exact
                                ? exact.mapPath(global, arc.closed())
                                : global.stream().map(warp::apply).toList()).orElse(global);
                final List<Point2D> sources = outlined.stream()
                        .map(state.content().postOutlinePreviewAdjustment()::apply)
                        .map(point -> state.content().manualSidePlacement().apply(side, point)).toList();
                result.add(new RetainedExterior.Path(side, sources, arc.closed()));
            }
        }
        return List.copyOf(result);
    }

    private static BoundaryExteriorArc mapExteriorArc(
            final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side,
            final RawExteriorArc rawArc,
            final String id) {
        final List<BoundaryFitSample> mapped = new ArrayList<>(rawArc.samples().size());
        for (final RawSample raw : rawArc.samples()) {
            final Point2D point = state.mapAtlasToPreview(side, raw.point());
            final Point2D mappedX = state.mapAtlasToPreview(side,
                    new Point2D(raw.point().x() + 1, raw.point().y()));
            final Point2D mappedY = state.mapAtlasToPreview(side,
                    new Point2D(raw.point().x(), raw.point().y() + 1));
            final double m00 = mappedX.x() - point.x();
            final double m10 = mappedX.y() - point.y();
            final double m01 = mappedY.x() - point.x();
            final double m11 = mappedY.y() - point.y();
            final double determinant = m00 * m11 - m01 * m10;
            if (!Double.isFinite(determinant) || Math.abs(determinant) < 1e-12) {
                continue;
            }
            mapped.add(new BoundaryFitSample(point, new Point2D(
                    (m11 * raw.normal().x() - m10 * raw.normal().y()) / determinant,
                    (-m01 * raw.normal().x() + m00 * raw.normal().y()) / determinant)));
        }
        if (mapped.size() < (rawArc.closed() ? 3 : 2)) {
            throw new IllegalStateException(
                    "The selected atlas exterior contains a piece too short to represent safely.");
        }
        final List<BoundaryFitSample> exact;
        if (state.content().hemisphereWarp().isPresent()) {
            final List<Point2D> rawPath = rawArc.samples().stream()
                    .map(RawSample::point).toList();
            final List<Point2D> exactPath = state.mapAtlasPathToPreview(
                    side, rawPath, rawArc.closed());
            exact = exactPath.stream().map(point -> {
                final BoundaryFitSample nearest = mapped.stream()
                        .min(Comparator.comparingDouble(sample -> Math.hypot(
                                sample.point().x() - point.x(),
                                sample.point().y() - point.y())))
                        .orElseThrow();
                return new BoundaryFitSample(point, nearest.normal());
            }).toList();
        } else {
            exact = List.copyOf(mapped);
        }
        return new BoundaryExteriorArc(id, exact, rawArc.closed());
    }

    /** Traces all exterior contours, then splits at side and medial-edge breaks. */
    private static List<RawExteriorArc> orderedExteriorArcs(
            final int width,
            final int height,
            final int[] labels,
            final boolean[] exterior,
            final ManualHemisphereWarp2D.AtlasSide side) {
        final List<ExteriorEdge> edges = new ArrayList<>();
        final Map<Long, List<Integer>> outgoing = new HashMap<>();
        final double middle = (width - 1.0) * 0.5;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (labels[y * width + x] == 0) {
                    continue;
                }
                final boolean onSelectedSide = side
                        == (x < middle
                                ? ManualHemisphereWarp2D.AtlasSide.LEFT
                                : ManualHemisphereWarp2D.AtlasSide.RIGHT);
                if (isExterior(width, height, exterior, x, y - 1)) {
                    addEdge(edges, outgoing, x, y, x + 1, y, 0, x, y, 0, -1,
                            onSelectedSide);
                }
                if (isExterior(width, height, exterior, x + 1, y)) {
                    addEdge(edges, outgoing, x + 1, y, x + 1, y + 1, 1, x, y, 1, 0,
                            onSelectedSide);
                }
                if (isExterior(width, height, exterior, x, y + 1)) {
                    addEdge(edges, outgoing, x + 1, y + 1, x, y + 1, 2, x, y, 0, 1,
                            onSelectedSide);
                }
                if (isExterior(width, height, exterior, x - 1, y)) {
                    addEdge(edges, outgoing, x, y + 1, x, y, 3, x, y, -1, 0,
                            onSelectedSide);
                }
            }
        }
        final boolean[] used = new boolean[edges.size()];
        final List<RawExteriorArc> result = new ArrayList<>();
        for (int start = 0; start < edges.size(); start++) {
            if (used[start]) {
                continue;
            }
            final List<ExteriorEdge> contour = new ArrayList<>();
            final long startVertex = edges.get(start).start();
            int index = start;
            boolean closed = false;
            while (index >= 0 && !used[index]) {
                final ExteriorEdge edge = edges.get(index);
                used[index] = true;
                contour.add(edge);
                if (edge.end() == startVertex) {
                    closed = true;
                    break;
                }
                int next = -1;
                int bestTurn = Integer.MAX_VALUE;
                for (final int candidate : outgoing.getOrDefault(edge.end(), List.of())) {
                    if (used[candidate]) {
                        continue;
                    }
                    final int turn =
                            Math.floorMod(edges.get(candidate).direction() - edge.direction(), 4);
                    final int rank =
                            switch (turn) {
                                case 1 -> 0; // Keep diagonal-touching components separate.
                                case 0 -> 1;
                                case 3 -> 2;
                                default -> 3;
                            };
                    if (rank < bestTurn) {
                        bestTurn = rank;
                        next = candidate;
                    }
                }
                index = next;
            }
            if (contour.isEmpty()) {
                continue;
            }
            int breakAt = -1;
            for (int position = 0; position < contour.size(); position++) {
                if (!contour.get(position).allowed()) {
                    breakAt = position;
                    break;
                }
            }
            if (breakAt < 0) {
                final List<RawSample> samples = distinctEdgeSamples(contour, 0, contour.size());
                if (samples.size() < 3) {
                    throw new IllegalStateException(
                            "An atlas exterior component is too small to represent as a closed Border arc.");
                }
                result.add(new RawExteriorArc(samples, closed));
                continue;
            }
            List<RawSample> run = new ArrayList<>();
            for (int offset = 1; offset <= contour.size(); offset++) {
                final ExteriorEdge edge = contour.get(
                        Math.floorMod(breakAt + offset, contour.size()));
                if (edge.allowed()) {
                    if (run.isEmpty() || !run.get(run.size() - 1).point()
                            .equals(edge.sample().point())) {
                        run.add(edge.sample());
                    }
                } else {
                    appendOpenArc(result, run);
                    run = new ArrayList<>();
                }
            }
            appendOpenArc(result, run);
        }
        return List.copyOf(result);
    }

    private static void appendOpenArc(
            final List<RawExteriorArc> result,
            final List<RawSample> samples) {
        if (samples.size() >= 2) {
            result.add(new RawExteriorArc(List.copyOf(samples), false));
        } else if (!samples.isEmpty()) {
            throw new IllegalStateException(
                    "An atlas exterior break leaves a piece too short to cover safely.");
        }
    }

    private static List<RawSample> distinctEdgeSamples(
            final List<ExteriorEdge> contour,
            final int from,
            final int count) {
        final List<RawSample> samples = new ArrayList<>();
        for (int offset = 0; offset < count; offset++) {
            final RawSample sample = contour.get(from + offset).sample();
            if (samples.isEmpty() || !samples.get(samples.size() - 1)
                    .point().equals(sample.point())) {
                samples.add(sample);
            }
        }
        if (samples.size() > 1 && samples.get(0).point().equals(
                samples.get(samples.size() - 1).point())) {
            samples.remove(samples.size() - 1);
        }
        return List.copyOf(samples);
    }

    private static void addEdge(
            final List<ExteriorEdge> edges,
            final Map<Long, List<Integer>> outgoing,
            final int startX,
            final int startY,
            final int endX,
            final int endY,
            final int direction,
            final int x,
            final int y,
            final int normalX,
            final int normalY,
            final boolean allowed) {
        outgoing.computeIfAbsent(vertex(startX, startY), ignored -> new ArrayList<>())
                .add(edges.size());
        edges.add(new ExteriorEdge(
                vertex(startX, startY), vertex(endX, endY), direction,
                new RawSample(new Point2D(x, y), new Point2D(normalX, normalY)),
                allowed));
    }

    private static long vertex(final int x, final int y) {
        return ((long) x << 32) | Integer.toUnsignedLong(y);
    }

    private record ExteriorEdge(
            long start, long end, int direction, RawSample sample, boolean allowed) {}

    private record RawExteriorArc(List<RawSample> samples, boolean closed) {
        private RawExteriorArc {
            samples = List.copyOf(samples);
        }
    }

    /**
     * Marks the two tissue-facing banks of any zero-label cleft that crosses
     * the raw atlas midline. Such a cleft is the interhemispheric seam even
     * when its background is connected to an image border, and therefore is
     * never an exterior fitting target.
     */
    private static boolean[] medialSeamBoundary(
            final int width,
            final int height,
            final int[] labels) {
        final boolean[] seam = new boolean[labels.length];
        final int leftMiddle = Math.max(0, (width - 1) / 2);
        final int rightMiddle = Math.min(width - 1, width / 2);
        for (int y = 0; y < height; y++) {
            int left = leftMiddle;
            while (left >= 0 && labels[y * width + left] == 0) {
                left--;
            }
            int right = rightMiddle;
            while (right < width && labels[y * width + right] == 0) {
                right++;
            }
            if (left < 0 || right >= width || right <= left + 1) {
                continue;
            }
            boolean allBackground = true;
            for (int x = left + 1; x < right; x++) {
                if (labels[y * width + x] != 0) {
                    allBackground = false;
                    break;
                }
            }
            if (allBackground) {
                seam[y * width + left] = true;
                seam[y * width + right] = true;
            }
        }
        return seam;
    }

    private static boolean[] exteriorBackground(
            final int width,
            final int height,
            final int[] labels) {
        final boolean[] exterior = new boolean[labels.length];
        final ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int x = 0; x < width; x++) {
            enqueueBackground(x, 0, width, labels, exterior, queue);
            enqueueBackground(x, height - 1, width, labels, exterior, queue);
        }
        for (int y = 0; y < height; y++) {
            enqueueBackground(0, y, width, labels, exterior, queue);
            enqueueBackground(width - 1, y, width, labels, exterior, queue);
        }
        while (!queue.isEmpty()) {
            final int index = queue.removeFirst();
            final int x = index % width;
            final int y = index / width;
            if (x > 0) {
                enqueueBackground(x - 1, y, width,
                        labels, exterior, queue);
            }
            if (x + 1 < width) {
                enqueueBackground(x + 1, y, width,
                        labels, exterior, queue);
            }
            if (y > 0) {
                enqueueBackground(x, y - 1, width,
                        labels, exterior, queue);
            }
            if (y + 1 < height) {
                enqueueBackground(x, y + 1, width,
                        labels, exterior, queue);
            }
        }
        return exterior;
    }

    private static void enqueueBackground(
            final int x,
            final int y,
            final int width,
            final int[] labels,
            final boolean[] exterior,
            final ArrayDeque<Integer> queue) {
        final int index = y * width + x;
        if (labels[index] == 0 && !exterior[index]) {
            exterior[index] = true;
            queue.addLast(index);
        }
    }

    private static boolean isExterior(
            final int width,
            final int height,
            final boolean[] exterior,
            final int x,
            final int y) {
        return x < 0 || x >= width || y < 0 || y >= height
                || exterior[y * width + x];
    }

    private static List<BoundaryFitSample> tissueExterior(
            final ReviewedTissueSupport support) {
        final List<BoundaryFitSample> samples = new ArrayList<>();
        for (final List<Point2D> polygon : support.polygons()) {
            final double orientation = Math.signum(
                    signedAreaTwice(polygon));
            for (int index = 0; index < polygon.size(); index++) {
                final Point2D previous = polygon.get(
                        (index + polygon.size() - 1) % polygon.size());
                final Point2D current = polygon.get(index);
                final Point2D next = polygon.get(
                        (index + 1) % polygon.size());
                final double tangentX = next.x() - previous.x();
                final double tangentY = next.y() - previous.y();
                if (Math.hypot(tangentX, tangentY) >= 1e-12) {
                    samples.add(new BoundaryFitSample(current,
                            orientation > 0
                                    ? new Point2D(tangentY, -tangentX)
                                    : new Point2D(-tangentY, tangentX)));
                }
            }
        }
        return downsample(samples, MAXIMUM_SAMPLES_PER_BOUNDARY);
    }

    /** Keep one actual contour; concatenating pieces invents tissue between them. */
    private static List<BoundaryFitSample> strictTissueExterior(
            final ReviewedTissueSupport support, final List<BoundaryFitSample> atlas) {
        if (atlas.isEmpty()) {
            throw new IllegalStateException("The active atlas side has no exposed border.");
        }
        final List<List<Point2D>> ranked =
                support.polygons().stream()
                        .sorted(
                                Comparator.comparingDouble(
                                        polygon -> componentDistance(polygon, atlas)))
                        .toList();
        if (ranked.isEmpty()) {
            throw new IllegalStateException("The detected tissue has no border to match.");
        }
        if (ranked.size() > 1
                && Math.abs(
                                componentDistance(ranked.get(0), atlas)
                                        - componentDistance(ranked.get(1), atlas))
                        < 0.5) {
            throw new IllegalStateException(
                    "Two tissue pieces are equally close to the active atlas side. Adjust its placement before preparing Border points.");
        }
        final List<Point2D> polygon = ranked.get(0);
        final List<BoundaryFitSample> samples = new ArrayList<>();
        final double direction = Math.signum(signedAreaTwice(polygon));
        for (int index = 0; index < polygon.size(); index++) {
            final Point2D previous = polygon.get(Math.floorMod(index - 1, polygon.size()));
            final Point2D point = polygon.get(index);
            final Point2D next = polygon.get((index + 1) % polygon.size());
            final double dx = next.x() - previous.x();
            final double dy = next.y() - previous.y();
            if (Math.hypot(dx, dy) > 1e-12) {
                samples.add(
                        new BoundaryFitSample(
                                point,
                                direction > 0 ? new Point2D(dy, -dx) : new Point2D(-dy, dx)));
            }
        }
        if (!samples.isEmpty()) {
            samples.add(samples.get(0));
        }
        return List.copyOf(samples);
    }

    private static double componentDistance(
            final List<Point2D> polygon, final List<BoundaryFitSample> atlas) {
        double sum = 0;
        final List<BoundaryFitSample> probes = downsample(atlas, 64);
        for (final BoundaryFitSample sample : probes) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int index = 0; index < polygon.size(); index++) {
                final Point2D first = polygon.get(index);
                final Point2D next = polygon.get((index + 1) % polygon.size());
                final double dx = next.x() - first.x();
                final double dy = next.y() - first.y();
                final double lengthSquared = dx * dx + dy * dy;
                final double fraction =
                        lengthSquared == 0
                                ? 0
                                : Math.max(
                                        0,
                                        Math.min(
                                                1,
                                                ((sample.point().x() - first.x()) * dx
                                                                + (sample.point().y() - first.y())
                                                                        * dy)
                                                        / lengthSquared));
                nearest =
                        Math.min(
                                nearest,
                                Math.hypot(
                                        sample.point().x() - first.x() - fraction * dx,
                                        sample.point().y() - first.y() - fraction * dy));
            }
            sum += nearest;
        }
        return sum / probes.size();
    }

    private static double signedAreaTwice(
            final List<Point2D> polygon) {
        double area = 0;
        for (int index = 0; index < polygon.size(); index++) {
            final Point2D first = polygon.get(index);
            final Point2D second = polygon.get(
                    (index + 1) % polygon.size());
            area += first.x() * second.y() - second.x() * first.y();
        }
        return area;
    }

    private static List<BoundaryFitSample> excludeProbableHalfCutEdge(
            final List<BoundaryFitSample> samples,
            final ObservedAnatomicalHemisphere observed,
            final AtlasOrientation orientation,
            final SectionGeometry geometry) {
        final boolean visibleOnImageLeft;
        if (observed == ObservedAnatomicalHemisphere.LEFT
                || observed == ObservedAnatomicalHemisphere.RIGHT) {
            visibleOnImageLeft = (observed
                    == ObservedAnatomicalHemisphere.LEFT)
                    != orientation.reflected();
        } else if (observed == ObservedAnatomicalHemisphere.UNSURE
                && geometry == SectionGeometry.IMAGE_LEFT_HALF) {
            visibleOnImageLeft = true;
        } else if (observed == ObservedAnatomicalHemisphere.UNSURE
                && geometry == SectionGeometry.IMAGE_RIGHT_HALF) {
            visibleOnImageLeft = false;
        } else {
            return samples;
        }
        double minimum = Double.POSITIVE_INFINITY;
        double maximum = Double.NEGATIVE_INFINITY;
        for (final BoundaryFitSample sample : samples) {
            minimum = Math.min(minimum, sample.point().x());
            maximum = Math.max(maximum, sample.point().x());
        }
        final double lower = minimum + 0.12 * (maximum - minimum);
        final double upper = minimum + 0.88 * (maximum - minimum);
        final List<BoundaryFitSample> filtered = samples.stream()
                .filter(sample -> visibleOnImageLeft
                        ? sample.point().x() <= upper
                        : sample.point().x() >= lower)
                .toList();
        return filtered.size() >= 4 ? filtered : samples;
    }

    private static <T> List<T> downsample(
            final List<T> values,
            final int maximum) {
        if (values.size() <= maximum) {
            return List.copyOf(values);
        }
        final List<T> sampled = new ArrayList<>(maximum);
        for (int index = 0; index < maximum; index++) {
            sampled.add(values.get((int) ((long) index
                    * values.size() / maximum)));
        }
        return List.copyOf(sampled);
    }

    private static List<BoundaryFitSample> sortAroundCentroid(
            final List<BoundaryFitSample> samples) {
        double x = 0;
        double y = 0;
        for (final BoundaryFitSample sample : samples) {
            x += sample.point().x();
            y += sample.point().y();
        }
        final double centreX = x / Math.max(1, samples.size());
        final double centreY = y / Math.max(1, samples.size());
        return samples.stream().sorted(Comparator.comparingDouble(sample ->
                Math.atan2(sample.point().y() - centreY,
                        sample.point().x() - centreX))).toList();
    }

    private static String placementSha256(
            final AffineTransform2D joined,
            final AffineTransform2D left,
            final AffineTransform2D right) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, joined);
            update(digest, left);
            update(digest, right);
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void update(
            final MessageDigest digest,
            final AffineTransform2D transform) {
        for (final double value : new double[]{
                transform.m00(), transform.m01(), transform.m02(),
                transform.m10(), transform.m11(), transform.m12()}) {
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(
                    Double.doubleToLongBits(value)).array());
        }
    }

    private record RawSample(Point2D point, Point2D normal) {
    }
}
