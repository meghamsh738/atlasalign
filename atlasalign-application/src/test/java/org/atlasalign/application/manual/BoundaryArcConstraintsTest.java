package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class BoundaryArcConstraintsTest {
    private static final String HASH = "a".repeat(64);
    private static final ManualHemisphereWarp2D.AtlasSide SIDE =
            ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final List<Point2D> CONCAVE =
            List.of(
                    point(100, 40),
                    point(40, 40),
                    point(40, 90),
                    point(75, 90),
                    point(75, 140),
                    point(40, 140),
                    point(40, 200),
                    point(100, 200));

    @Test
    void detectedConcaveArcKeepsItsTraversalAndEveryCorner() {
        final List<Point2D> tissue =
                CONCAVE.stream().map(point -> point(point.x() - 3, point.y() + 2)).toList();
        final BoundaryWarpRequest request =
                request(
                        CONCAVE,
                        tissue,
                        List.of(match("last", 7, tissue, true), match("first", 0, tissue, true)),
                        Optional.empty());
        final List<BoundaryArcConstraints.Sample> samples = BoundaryArcConstraints.sample(request);

        for (final Point2D corner : tissue) {
            assertTrue(
                    samples.stream()
                            .anyMatch(
                                    sample ->
                                            distance(sample.target(), corner)
                                                    <= BoundaryArcConstraints.OUTLINE_TOLERANCE));
        }
        assertTrue(samples.size() <= BoundaryArcConstraints.MAXIMUM_SAMPLES);
        assertEquals(samples, BoundaryArcConstraints.sample(request));
        assertTrue(
                samples.stream()
                        .allMatch(
                                sample ->
                                        Math.abs(sample.target().x() - sample.source().x() + 3)
                                                        < 1e-8
                                                && Math.abs(
                                                                sample.target().y()
                                                                        - sample.source().y()
                                                                        - 2)
                                                        < 1e-8));
    }

    @Test
    void manualEndpointOverridesDetectionAndBlendsAcrossItsArc() {
        final List<Point2D> atlas = List.of(point(40, 40), point(40, 100), point(40, 160));
        final List<Point2D> tissue =
                List.of(
                        point(35, 40),
                        point(35, 100),
                        point(35, 160),
                        point(180, 160),
                        point(180, 40));
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                atlas.get(0),
                                tissue.get(0),
                                BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                                true),
                        new BoundaryFitMatch(
                                "middle",
                                atlas.get(1),
                                point(30, 100),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                atlas.get(2),
                                tissue.get(2),
                                BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                                true));
        final List<BoundaryArcConstraints.Sample> samples =
                BoundaryArcConstraints.sample(request(atlas, tissue, matches, Optional.empty()));

        assertTrue(
                samples.contains(new BoundaryArcConstraints.Sample(atlas.get(1), point(30, 100))));
        assertFalse(
                samples.stream()
                        .anyMatch(
                                sample ->
                                        sample.source().equals(atlas.get(1))
                                                && sample.target().equals(tissue.get(1))));
        assertTrue(samples.stream().allMatch(sample -> sample.target().x() <= 35));
    }

    @Test
    void offContourManualAnchorsDoNotShiftTheAcceptedVisibleContour() {
        final List<Point2D> atlas = List.of(point(40, 40), point(40, 100), point(40, 160));
        final List<Point2D> tissue =
                List.of(
                        point(35, 40),
                        point(35, 100),
                        point(35, 160),
                        point(180, 160),
                        point(180, 40));
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                point(41, 40),
                                tissue.get(0),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                point(41, 160),
                                tissue.get(2),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true));
        final BoundaryWarpRequest request = request(atlas, tissue, matches, Optional.empty());

        final List<BoundaryArcConstraints.Sample> samples =
                BoundaryArcConstraints.auditSamples(request);

        assertTrue(
                samples.contains(new BoundaryArcConstraints.Sample(point(41, 40), tissue.get(0))),
                "the assigned endpoint remains a separate exact anchor");
        assertTrue(
                samples.contains(new BoundaryArcConstraints.Sample(point(40, 100), tissue.get(1))),
                "whole-arc audit must inspect the actual exterior rather than a parallel shifted curve");
        assertTrue(
                samples.stream()
                        .filter(sample -> sample.source().y() > 40 && sample.source().y() < 160)
                        .allMatch(sample -> sample.source().x() == 40));
        assertTrue(
                BoundaryArcConstraints.sample(request)
                        .contains(new BoundaryArcConstraints.Sample(point(40, 40), tissue.get(0))),
                "fitting must constrain the actual contour endpoints independently as well");
    }

    @Test
    void excludedPointReleasesBothNeighboringDetectedArcs() {
        final List<Point2D> tissue =
                CONCAVE.stream().map(point -> point(point.x() - 3, point.y())).toList();
        final List<BoundaryArcConstraints.Sample> samples =
                BoundaryArcConstraints.sample(
                        request(
                                CONCAVE,
                                tissue,
                                List.of(
                                        match("first", 0, tissue, true),
                                        match("ignored", 3, tissue, false),
                                        match("next", 5, tissue, true),
                                        match("last", 7, tissue, true)),
                                Optional.empty()));

        assertTrue(
                samples.contains(new BoundaryArcConstraints.Sample(CONCAVE.get(0), tissue.get(0))));
        assertFalse(
                samples.stream()
                        .anyMatch(sample -> sample.source().y() > 40 && sample.source().y() < 140),
                "No dense detector constraints may cross the released interval");
        assertTrue(samples.stream().anyMatch(sample -> sample.source().equals(CONCAVE.get(6))));
    }

    @Test
    void closedContourIncludesTheClosingArcButOpenSideNeverCrossesTheSeam() {
        final List<Point2D> open =
                List.of(point(80, 40), point(40, 40), point(40, 200), point(80, 200));
        final List<Point2D> tissue =
                List.of(
                        point(75, 40),
                        point(35, 40),
                        point(35, 200),
                        point(75, 200),
                        point(95, 120));
        final List<BoundaryFitMatch> matches = new ArrayList<>();
        for (int index = 0; index < open.size(); index++) {
            matches.add(
                    new BoundaryFitMatch(
                            "p" + index,
                            open.get(index),
                            tissue.get(index),
                            BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                            true));
        }
        final List<Point2D> closed = new ArrayList<>(open);
        closed.add(open.get(0));
        final var openSamples =
                BoundaryArcConstraints.sample(request(open, tissue, matches, Optional.empty()));
        final var closedSamples =
                BoundaryArcConstraints.sample(request(closed, tissue, matches, Optional.empty()));
        assertFalse(openSamples.stream().anyMatch(sample -> sample.target().x() > 75));
        assertTrue(
                closedSamples.stream().anyMatch(sample -> sample.target().equals(point(95, 120))));
    }

    @Test
    void denseSourcesAreRecoveredThroughTheInstalledInverse() {
        final List<ManualWarpControl> controls =
                List.of(
                        control("a", 35, 35), control("b", 100, 35),
                        control("c", 35, 210), control("d", 100, 210));
        final ManualHemisphereWarp2D prior =
                ManualHemisphereWarp2D.fit(
                        controls,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.FULL,
                        midline(),
                        400,
                        300);
        final List<Point2D> atlas =
                CONCAVE.stream().map(point -> prior.apply(SIDE, point)).toList();
        final List<Point2D> tissue =
                atlas.stream().map(point -> point(point.x() - 2, point.y())).toList();
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                atlas.get(0),
                                tissue.get(0),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                atlas.get(7),
                                tissue.get(7),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true));
        final var samples =
                BoundaryArcConstraints.sample(request(atlas, tissue, matches, Optional.of(prior)));
        assertTrue(samples.size() > 2);
        for (final var sample : samples) {
            final Point2D installed = prior.apply(SIDE, sample.source());
            assertEquals(installed.x() - 2, sample.target().x(), 1e-7);
            assertEquals(installed.y(), sample.target().y(), 1e-7);
        }
    }

    @Test
    void crossedTissueAssignmentsFailClearly() {
        final List<BoundaryFitMatch> matches =
                List.of(
                        match("a", 0, CONCAVE, true),
                        new BoundaryFitMatch(
                                "b",
                                CONCAVE.get(1),
                                CONCAVE.get(5),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "c",
                                CONCAVE.get(5),
                                CONCAVE.get(1),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        match("d", 7, CONCAVE, true));
        assertThrows(
                ManualWarpException.class,
                () ->
                        BoundaryArcConstraints.sample(
                                request(CONCAVE, CONCAVE, matches, Optional.empty())));
    }

    @Test
    void suggestionsFollowPhysicalConcaveArcLengthAndIncludeBothEnds() {
        final List<Point2D> tissue =
                CONCAVE.stream().map(point -> point(point.x() - 2, point.y())).toList();
        final var suggested =
                new BoundaryWarpSolver()
                        .suggest(request(CONCAVE, tissue, List.of(), Optional.empty()), 4);
        final var expected = List.of(CONCAVE.get(0), point(140.0 / 3, 90),
                point(40, 430.0 / 3), CONCAVE.get(7));
        assertEquals(4, suggested.matches().size());
        for (int i = 0; i < expected.size(); i++)
            assertEquals(0, distance(expected.get(i),
                    suggested.matches().get(i).atlasPreviewPoint()), 1e-8);
    }

    @Test
    void wholeArcAuditFindsMeshEdgeExcursionsBetweenExactEndpoints() {
        final List<Point2D> atlas = List.of(point(40, 40), point(40, 200));
        final List<Point2D> tissue =
                List.of(point(40, 40), point(40, 200), point(180, 200), point(180, 40));
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                atlas.get(0),
                                atlas.get(0),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                atlas.get(1),
                                atlas.get(1),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true));
        final List<ManualWarpControl> controls =
                List.of(
                        new ManualWarpControl(
                                "first",
                                SIDE,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "interior",
                                atlas.get(0),
                                atlas.get(0)),
                        new ManualWarpControl(
                                "last",
                                SIDE,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "interior",
                                atlas.get(1),
                                atlas.get(1)),
                        new ManualWarpControl(
                                "bulge",
                                SIDE,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "interior",
                                point(40, 113.17),
                                point(39, 113.17)),
                        new ManualWarpControl(
                                "inside",
                                SIDE,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "interior",
                                point(120, 120),
                                point(120, 120)));
        final var candidate =
                ManualHemisphereWarp2D.fit(
                        controls,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.FULL,
                        midline(),
                        400,
                        300);
        final var request = request(atlas, tissue, matches, Optional.empty());
        assertEquals(
                2,
                BoundaryArcConstraints.sample(request).size(),
                "The desired straight arc only needs endpoint constraints before fitting");
        assertEquals(1.0, BoundaryArcConstraints.maximumResidual(request, candidate), 1e-8);
        assertTrue(
                BoundaryArcConstraints.auditSamples(request, candidate).stream()
                        .anyMatch(sample -> distance(sample.source(), point(40, 113.17)) < 1e-8),
                "The audit must include the true mesh kink rather than just regular probes");
    }

    @Test
    void oldControlsBeyondTheAvailableArcStayExactWithoutInventingABridge() {
        final List<Point2D> atlas = List.of(point(40, 40), point(40, 200));
        final List<Point2D> tissue =
                List.of(point(35, 40), point(35, 200), point(180, 200), point(180, 40));
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                atlas.get(0),
                                tissue.get(0),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                atlas.get(1),
                                tissue.get(1),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true),
                        new BoundaryFitMatch(
                                "other-piece",
                                point(120, 220),
                                point(120, 210),
                                BoundaryFitMatchOrigin.USER_PLACED,
                                true));
        final var samples =
                BoundaryArcConstraints.sample(request(atlas, tissue, matches, Optional.empty()));
        assertEquals(3, samples.size());
        assertTrue(
                samples.contains(
                        new BoundaryArcConstraints.Sample(point(120, 220), point(120, 210))));
    }

    @Test
    void resetRequestedMovesKeepsTheCurrentArcBetweenEndpoints() {
        final List<Point2D> tissue =
                CONCAVE.stream().map(point -> point(point.x() - 10, point.y())).toList();
        final List<BoundaryFitMatch> matches =
                List.of(
                        new BoundaryFitMatch(
                                "first",
                                CONCAVE.get(0),
                                CONCAVE.get(0),
                                BoundaryFitMatchOrigin.CURRENT_BORDER,
                                true),
                        new BoundaryFitMatch(
                                "last",
                                CONCAVE.get(7),
                                CONCAVE.get(7),
                                BoundaryFitMatchOrigin.CURRENT_BORDER,
                                true));
        final var samples =
                BoundaryArcConstraints.sample(request(CONCAVE, tissue, matches, Optional.empty()));
        assertTrue(samples.size() > 2);
        assertTrue(
                samples.stream()
                        .allMatch(sample -> distance(sample.source(), sample.target()) < 1e-8),
                "Reset must leave every point of the current arc unchanged, not refit detection between dots");
        final var moved = List.of(matches.get(0).withTissuePoint(point(98, 40)), matches.get(1));
        final var movedSamples =
                BoundaryArcConstraints.sample(request(CONCAVE, tissue, moved, Optional.empty()));
        assertTrue(
                movedSamples.stream()
                        .allMatch(sample -> distance(sample.source(), sample.target()) <= 2 + 1e-8),
                "A small correction after Reset must not restore old detector movements");
    }

    @Test
    void practicalBorderUsesTheSameCurrentCurveAndAllowsOnlyItsInterDotTolerance() {
        final var request = straightRequest(false);
        final var strictSamples = BoundaryArcConstraints.sample(
                request, BoundaryArcFitMode.CURRENT_BORDER);
        final var practicalSamples = BoundaryArcConstraints.sample(
                request, BoundaryArcFitMode.PRACTICAL_BORDER);
        assertEquals(strictSamples, practicalSamples,
                "The practical mode changes only the between-dot acceptance tolerance");
        assertEquals(BoundaryArcConstraints.AUDIT_TOLERANCE,
                BoundaryArcConstraints.auditTolerance(BoundaryArcFitMode.CURRENT_BORDER), 0);
        assertEquals(2.0 - 1e-6,
                BoundaryArcConstraints.auditTolerance(BoundaryArcFitMode.PRACTICAL_BORDER), 0);

        final var warp = slightlyUnevenStraightWarp();
        final double actualGap = BoundaryArcConstraints.maximumResidual(
                request, warp, BoundaryArcFitMode.PRACTICAL_BORDER);
        final double strictGap = BoundaryArcConstraints.maximumResidual(
                request, warp, BoundaryArcFitMode.CURRENT_BORDER);
        assertTrue(actualGap > BoundaryArcConstraints.OUTLINE_TOLERANCE,
                "The fixture has a real, sub-two-pixel normal gap between its pinned endpoints");
        assertTrue(actualGap <= BoundaryArcConstraints.auditTolerance(
                BoundaryArcFitMode.PRACTICAL_BORDER), "actual gap=" + actualGap);
        assertTrue(strictGap > BoundaryArcConstraints.auditTolerance(
                BoundaryArcFitMode.CURRENT_BORDER), "strict gap=" + strictGap);
        for (final var match : request.matches()) {
            if (match.included()) {
                assertEquals(0, distance(
                        warp.apply(SIDE, request.baselineFor(match.id()).sourcePoint()),
                        match.tissuePreviewPoint()), 1e-6);
            }
        }
    }

    @Test
    void completeAuditAcceptsUnevenStretchAlongTheSameStraightCurve() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(false);
        final double uniformResidual =
                BoundaryArcConstraints.auditSamples(request).stream()
                        .mapToDouble(sample -> distance(warp.apply(SIDE, sample.source()), sample.target()))
                        .max()
                        .orElseThrow();
        assertEquals(5, uniformResidual, 1e-7);
        assertEquals(0, BoundaryArcConstraints.maximumResidual(request, warp), 1e-7);
        for (double y = 40; y <= 200; y += 0.1) {
            final Point2D source = point(40, y);
            final Point2D target = warp.apply(SIDE, source);
            assertEquals(40, target.x(), 1e-8);
            assertTrue(target.y() >= 40 - 1e-8 && target.y() <= 200 + 1e-8);
            assertTrue(distance(source, warp.inverse(SIDE, target)) < 1e-6);
        }
        assertEquals(point(40, 40), warp.apply(SIDE, point(40, 40)));
        assertEquals(point(40, 200), warp.apply(SIDE, point(40, 200)));
        assertTrue(
                BoundaryArcConstraints.auditSamples(request, warp).stream()
                        .anyMatch(sample -> Math.abs(sample.target().y() - 100) < 1e-8
                                && Math.abs(sample.source().y() - 100) > 1),
                "The target corner's inverse correspondence must be checked too");
    }

    @Test
    void completeAuditAcceptsConcaveCurveButCannotSkipADetour() {
        final var warp = unevenStraightWarp();
        final List<Point2D> tissue = new ArrayList<>(warp.mapPath(CONCAVE, false));
        final Point2D last = tissue.get(tissue.size() - 1);
        tissue.add(point(180, 200));
        tissue.add(point(180, 40));
        final var concave =
                request(
                        CONCAVE,
                        tissue,
                        List.of(assigned("first", CONCAVE.get(0), tissue.get(0), true),
                                assigned("last", CONCAVE.get(CONCAVE.size() - 1), last, true)),
                        Optional.empty());
        assertEquals(0, BoundaryArcConstraints.maximumResidual(concave, warp), 1e-7);

        final var straight = straightRequest(false);
        final var detour =
                request(
                        straight.atlasBoundary().stream().map(BoundaryFitSample::point).toList(),
                        List.of(point(40, 40), point(10, 40), point(10, 200), point(40, 200),
                                point(180, 200), point(180, 40)),
                        straight.matches(),
                        Optional.empty());
        assertTrue(BoundaryArcConstraints.maximumResidual(detour, warp) >= 30 - 1e-7,
                "Exact endpoint matches must not hide an unvisited target detour");
    }

    @Test
    void slidingProjectorBindsRawVerticesWithoutMissingSampleBarriers() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(false);
        final var initial = BoundaryArcConstraints.sample(request, warp);
        final Point2D extraSource =
                BoundaryArcConstraints.auditSamples(request, warp).stream()
                        .map(BoundaryArcConstraints.Sample::source)
                        .filter(source -> source.y() > 70 && source.y() < 120)
                        .filter(source -> initial.stream().noneMatch(sample -> distance(sample.source(), source) < 1e-7))
                        .findFirst()
                        .orElseThrow();
        final var projector = BoundaryArcConstraints.targetProjector(request, warp);
        final List<Point2D> source = List.of(point(40, 40), extraSource, point(40, 200));
        final double[] x = {40, 43, 40};
        final double[] y = {40, 160, 200};
        final boolean[] soft = {false, true, false};
        final java.util.Map<Integer, Point2D> targets = new java.util.HashMap<>();
        targets.put(0, point(40, 40));
        targets.put(1, warp.apply(SIDE, extraSource));
        targets.put(2, point(40, 200));

        projector.project(ManualHemisphereWarp2D.AtlasSide.RIGHT, source, x, y, soft, targets, 0.4);
        assertEquals(43, x[1], 0);
        projector.project(SIDE, source, x, y, soft, targets, 0.4);
        assertEquals(point(40, 160), targets.get(1),
                "Raw nodes omitted from the actual mesh must not freeze tangential movement");
        assertTrue(distance(point(x[1], y[1]), targets.get(1)) <= 0.4 + 1e-10);
        assertEquals(point(40, 40), targets.get(0));
        assertEquals(point(40, 200), targets.get(2));
        assertEquals(40, y[0], 0);
        assertEquals(200, y[2], 0);
    }

    @Test
    void slidingProjectorRebindsAnAnchorBetweenRegeneratedSamples() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(false);
        final var inserted = point(40, 93.123456789);
        assertTrue(BoundaryArcConstraints.auditSamples(request, warp).stream()
                .noneMatch(sample -> distance(sample.source(), inserted) < 1e-7));
        final var source = List.of(point(40, 40), inserted, point(40, 200));
        final double[] x = {40, 43, 40}, y = {40, 155, 200};
        final var targets = new java.util.HashMap<Integer, Point2D>();
        targets.put(0, point(40, 40));
        targets.put(1, point(42, 100));
        targets.put(2, point(40, 200));
        BoundaryArcConstraints.targetProjector(request, warp).project(
                SIDE, source, x, y, new boolean[] {false, true, false}, targets, .3);
        assertEquals(point(40, 155), targets.get(1));
        assertEquals(40.3, x[1], 1e-9);
        assertEquals(155, y[1], 1e-9);
    }

    @Test
    void slidingProjectorKeepsHardPinsAndMonotoneOrder() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(false);
        final List<Point2D> source =
                List.of(point(40, 40), point(40, 80), point(40, 100), point(40, 140), point(40, 200));
        final double[] x = {40, 43, 40, 43, 40};
        final double[] y = {40, 170, 95, 60, 200};
        final boolean[] soft = {false, true, false, true, false};
        final java.util.Map<Integer, Point2D> targets = new java.util.HashMap<>();
        for (int index = 0; index < source.size(); index++) {
            targets.put(index, warp.apply(SIDE, source.get(index)));
        }
        BoundaryArcConstraints.targetProjector(request, warp)
                .project(SIDE, source, x, y, soft, targets, 0.4);
        assertEquals(point(40, 95), targets.get(2));
        assertEquals(95, y[2], 0);
        for (int index = 1; index < source.size(); index++) {
            assertTrue(targets.get(index).y() >= targets.get(index - 1).y() - 1e-8);
            if (soft[index]) {
                assertTrue(distance(point(x[index], y[index]), targets.get(index)) <= 0.4 + 1e-10);
            }
        }
    }

    @Test
    void releasedArcsHaveNoSlidingTargetsOrRetentionConstraints() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(true);
        assertEquals(2, BoundaryArcConstraints.sample(request, warp).size());
        assertEquals(2, BoundaryArcConstraints.auditSamples(request, warp).size());
        assertEquals(2, BoundaryArcConstraints.retentionSamples(request, warp).size());
        assertTrue(BoundaryArcConstraints.retentionChains(request, warp).isEmpty());
        final double[] x = {43};
        final double[] y = {120};
        final var targets = new java.util.HashMap<Integer, Point2D>();
        targets.put(0, point(40, 100));
        BoundaryArcConstraints.targetProjector(request, warp)
                .project(SIDE, List.of(point(40, 100)), x, y, new boolean[] {true}, targets, 0.4);
        assertEquals(43, x[0], 0);
        assertEquals(120, y[0], 0);
        assertEquals(point(40, 100), targets.get(0));
    }

    @Test
    void retentionKeepsAchievedBendsWithoutAddingAuditOnlyTargetCorners() {
        final var warp = unevenStraightWarp();
        final var request = straightRequest(false);
        final var audit = BoundaryArcConstraints.auditSamples(request, warp);
        final var retained = BoundaryArcConstraints.retentionSamples(request, warp);
        assertTrue(retained.size() < audit.size());
        assertTrue(retained.stream().anyMatch(sample -> sample.source().equals(point(40, 100))));
        for (final var sample : retained) {
            assertTrue(distance(warp.apply(SIDE, sample.source()), sample.target()) < 1e-8);
        }
        assertTrue(audit.stream().anyMatch(sample -> Math.abs(sample.target().y() - 100) < 1e-8
                && retained.stream().noneMatch(pin -> distance(pin.source(), sample.source()) < 1e-7)),
                "A target corner on a straight achieved segment remains audit-only");
    }

    private static ManualHemisphereWarp2D unevenStraightWarp() {
        final List<ManualWarpControl> controls = new ArrayList<>();
        int index = 0;
        for (final double[] coordinates : new double[][] {
                {40, 40, 40}, {40, 200, 200}, {120, 40, 40}, {120, 200, 200}, {40, 100, 95}}) {
            controls.add(new ManualWarpControl("uneven-" + index++, SIDE,
                    ManualWarpControlOrigin.REGULAR_INTERIOR_GRID, "interior",
                    point(coordinates[0], coordinates[1]), point(coordinates[0], coordinates[2])));
        }
        return ManualHemisphereWarp2D.fitConstrained(
                Optional.empty(), controls,
                new ManualWarpConstraints(controls.stream().map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet()), List.of(), java.util.Set.of()),
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.FULL,
                midline(), 400, 300);
    }

    private static ManualHemisphereWarp2D slightlyUnevenStraightWarp() {
        final List<ManualWarpControl> controls = new ArrayList<>();
        int index = 0;
        for (final double[] coordinates : new double[][] {
                {40, 40, 40, 40}, {40, 200, 40, 200}, {120, 40, 120, 40},
                {120, 200, 120, 200}, {40, 100, 41.5, 100}}) {
            controls.add(new ManualWarpControl("practical-" + index++, SIDE,
                    ManualWarpControlOrigin.REGULAR_INTERIOR_GRID, "interior",
                    point(coordinates[0], coordinates[1]), point(coordinates[2], coordinates[3])));
        }
        return ManualHemisphereWarp2D.fitConstrained(
                Optional.empty(), controls,
                new ManualWarpConstraints(controls.stream().map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet()), List.of(), java.util.Set.of()),
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.FULL,
                midline(), 400, 300);
    }

    private static BoundaryWarpRequest straightRequest(final boolean releaseMiddle) {
        final List<Point2D> atlas = List.of(point(40, 40), point(40, 100), point(40, 200));
        final List<BoundaryFitMatch> matches = new ArrayList<>();
        matches.add(assigned("first", atlas.get(0), atlas.get(0), true));
        if (releaseMiddle) matches.add(assigned("released", atlas.get(1), atlas.get(1), false));
        matches.add(assigned("last", atlas.get(2), atlas.get(2), true));
        return request(atlas,
                List.of(point(40, 40), point(40, 100), point(40, 200), point(180, 200), point(180, 40)),
                matches, Optional.empty());
    }

    private static BoundaryFitMatch assigned(
            final String id, final Point2D source, final Point2D target, final boolean included) {
        return new BoundaryFitMatch(id, source, target, BoundaryFitMatchOrigin.USER_PLACED, included);
    }

    private static ManualWarpControl control(final String id, final double x, final double y) {
        return new ManualWarpControl(
                id,
                SIDE,
                ManualWarpControlOrigin.REGULAR_INTERIOR_GRID,
                "interior",
                point(x, y),
                point(x - 1, y));
    }

    private static BoundaryFitMatch match(
            final String id, final int index, final List<Point2D> tissue, final boolean included) {
        return new BoundaryFitMatch(
                id,
                CONCAVE.get(index),
                tissue.get(index),
                BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                included);
    }

    private static BoundaryWarpRequest request(
            final List<Point2D> atlas,
            final List<Point2D> tissue,
            final List<BoundaryFitMatch> matches,
            final Optional<ManualHemisphereWarp2D> prior) {
        return new BoundaryWarpRequest(
                1,
                SIDE,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL,
                samples(atlas),
                samples(tissue),
                matches,
                prior.map(ManualHemisphereWarp2D::controls).orElse(List.of()),
                prior,
                midline(),
                400,
                300,
                new ManualWarpPrecondition(
                        HASH,
                        HASH,
                        Optional.empty(),
                        false,
                        Optional.empty(),
                        prior.map(warp -> warp.diagnostics().contentSha256())),
                HASH,
                HASH);
    }

    private static ManualHemisphereWarp2D.MidlineSegment midline() {
        return new ManualHemisphereWarp2D.MidlineSegment(point(199.5, 0), point(199.5, 299));
    }

    private static List<BoundaryFitSample> samples(final List<Point2D> points) {
        return points.stream().map(point -> new BoundaryFitSample(point, point(-1, 0))).toList();
    }

    private static Point2D point(final double x, final double y) {
        return new Point2D(x, y);
    }

    private static double distance(final Point2D first, final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }
}
