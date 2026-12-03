package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

/** Coordinate-only regression for extending a preserved Border with soft curve constraints. */
class SoftBoundaryContinuationTest {

    private static final int WIDTH = 400;
    private static final int HEIGHT = 300;
    private static final String HASH = "a".repeat(64);
    private static final ManualHemisphereWarp2D.AtlasSide SIDE =
            ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final AtlasOrientation ORIENTATION =
            AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT;
    private static final ManualHemisphereWarp2D.MidlineSegment MIDLINE =
            new ManualHemisphereWarp2D.MidlineSegment(p(199.5, 0), p(199.5, HEIGHT - 1));

    @Test
    void coverageExtensionKeepsExactEndpointsAndFitsTheCompleteSoftBorderCurve() {
        final List<Point2D> originalArc = List.of(
                p(198, 280), p(145, 270), p(75, 220), p(40, 150),
                p(75, 80), p(145, 35), p(198, 20));
        final List<Point2D> originalTissue = closedTissue(originalArc);
        final List<BoundaryFitMatch> originalMatches = List.of(
                match("old-lower-1", originalArc.get(1)),
                match("old-lower-2", originalArc.get(2)),
                match("old-upper-2", originalArc.get(4)),
                match("old-upper-1", originalArc.get(5)));
        final BoundaryWarpRequest firstRequest = request(
                originalArc, originalTissue, originalMatches, List.of(), Optional.empty(), 1);
        final BoundaryWarpCandidate first = new BoundaryWarpSolver().solveStrict(
                firstRequest, () -> false, BoundaryArcFitMode.CURRENT_BORDER);
        final ManualHemisphereWarp2D prior = first.validatedWarp();
        final var priorSnapshot = prior.snapshot();

        // The two newly covered tips slide along the same simple outer contour,
        // toward each other, while the four previously accepted targets stay fixed.
        final List<Point2D> updatedTissue = closedTissue(List.of(
                p(198.8, 250), originalArc.get(1), originalArc.get(2), originalArc.get(3),
                originalArc.get(4), originalArc.get(5), p(198.8, 50)));
        final List<Point2D> currentArc = originalArc.stream()
                .map(point -> prior.apply(SIDE, point)).toList();
        final List<BoundaryFitMatch> updatedMatches = new ArrayList<>();
        for (final BoundaryFitMatch old : originalMatches) {
            final int index = originalArc.indexOf(old.atlasPreviewPoint());
            updatedMatches.add(new BoundaryFitMatch(old.id(), currentArc.get(index),
                    old.tissuePreviewPoint(), old.origin(), true));
        }
        updatedMatches.add(new BoundaryFitMatch("coverage-lower", currentArc.get(0),
                p(198.8, 250), BoundaryFitMatchOrigin.CURRENT_BORDER, true));
        updatedMatches.add(new BoundaryFitMatch("coverage-upper", currentArc.get(currentArc.size() - 1),
                p(198.8, 50), BoundaryFitMatchOrigin.CURRENT_BORDER, true));

        final BoundaryWarpRequest updatedRequest = requestWithPrior(
                currentArc, updatedTissue, updatedMatches, firstRequest, prior, 2);
        final BoundaryWarpCandidate updated = new BoundaryWarpSolver().solveStrict(
                updatedRequest, () -> false, BoundaryArcFitMode.CURRENT_BORDER);

        assertEquals(1, updated.safeStepFraction());
        assertTrue(updated.completesRequestedWarp());
        assertTrue(BoundaryArcConstraints.maximumResidual(
                updatedRequest, updated.validatedWarp(), BoundaryArcFitMode.CURRENT_BORDER)
                <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        for (final BoundaryFitMatch match : updatedMatches) {
            assertPoint(match.tissuePreviewPoint(), updated.validatedWarp().apply(
                    SIDE, updatedRequest.baselineFor(match.id()).sourcePoint()));
        }
        assertEquals(priorSnapshot, prior.snapshot(), "A preview must not mutate its installed base.");
    }

    private static BoundaryWarpRequest request(
            final List<Point2D> atlas,
            final List<Point2D> tissue,
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> prior,
            final long revision) {
        return new BoundaryWarpRequest(revision, SIDE, ORIENTATION, ReviewSectionMode.HALF,
                samples(atlas), samples(tissue), matches, priorControls, prior, MIDLINE,
                WIDTH, HEIGHT, precondition(prior), HASH, HASH);
    }

    private static BoundaryWarpRequest requestWithPrior(
            final List<Point2D> atlas,
            final List<Point2D> tissue,
            final List<BoundaryFitMatch> matches,
            final BoundaryWarpRequest original,
            final ManualHemisphereWarp2D prior,
            final long revision) {
        final Map<String, String> assignments = new HashMap<>();
        final List<BoundaryWarpBaselinePoint> baselines = new ArrayList<>();
        for (int index = 0; index < matches.size(); index++) {
            final BoundaryFitMatch match = matches.get(index);
            final BoundaryWarpBaselinePoint old = original.baselinePoints().stream()
                    .filter(point -> point.matchId().equals(match.id())).findFirst().orElse(null);
            final Point2D source = old == null
                    ? prior.inverse(SIDE, match.atlasPreviewPoint()) : old.sourcePoint();
            final String controlId = old == null
                    ? String.format("outer-boundary-left-draft-%02d-%s", index + 1,
                            Integer.toUnsignedString(match.id().hashCode(), 16))
                    : old.controlId();
            baselines.add(new BoundaryWarpBaselinePoint(match.id(), controlId,
                    source, prior.apply(SIDE, source)));
            assignments.put(match.id(), "legacy-exterior");
        }
        final List<BoundaryFitSample> atlasSamples = samples(atlas);
        final BoundaryExteriorArc exterior = BoundaryExteriorArc.fromLegacy(atlasSamples);
        return new BoundaryWarpRequest(revision, SIDE, ORIENTATION, ReviewSectionMode.HALF,
                atlasSamples, samples(tissue), matches, baselines, prior.controls(),
                Optional.of(prior), MIDLINE, WIDTH, HEIGHT, precondition(Optional.of(prior)),
                HASH, HASH, List.of(exterior), assignments);
    }

    private static ManualWarpPrecondition precondition(
            final Optional<ManualHemisphereWarp2D> prior) {
        return new ManualWarpPrecondition(HASH, HASH, Optional.empty(), false,
                Optional.empty(), prior.map(warp -> warp.diagnostics().contentSha256()));
    }

    private static List<Point2D> closedTissue(final List<Point2D> arc) {
        final List<Point2D> result = new ArrayList<>(arc);
        result.add(p(215, arc.get(arc.size() - 1).y()));
        result.add(p(215, arc.get(0).y()));
        return List.copyOf(result);
    }

    private static List<BoundaryFitSample> samples(final List<Point2D> points) {
        return points.stream().map(point -> new BoundaryFitSample(point, p(-1, 0))).toList();
    }

    private static BoundaryFitMatch match(final String id, final Point2D point) {
        return new BoundaryFitMatch(id, point, point, BoundaryFitMatchOrigin.CURRENT_BORDER, true);
    }

    private static Point2D p(final double x, final double y) {
        return new Point2D(x, y);
    }

    private static void assertPoint(final Point2D expected, final Point2D actual) {
        assertEquals(expected.x(), actual.x(), 1e-6);
        assertEquals(expected.y(), actual.y(), 1e-6);
    }
}
