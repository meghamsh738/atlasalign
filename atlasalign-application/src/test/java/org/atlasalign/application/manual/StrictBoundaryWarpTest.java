package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class StrictBoundaryWarpTest {
    private static final ManualHemisphereWarp2D.AtlasSide SIDE =
            ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final ManualHemisphereWarp2D.MidlineSegment MID =
            new ManualHemisphereWarp2D.MidlineSegment(p(200, 0), p(200, 299));

    @Test
    void identicalEffectiveTargetsUseTheSameWarpForPreviewAndAutomaticApply() {
        final var atlas = List.of(p(100, 40), p(40, 40), p(40, 230), p(100, 230));
        final var tissue = List.of(p(100, 37), p(36, 38), p(35, 235), p(100, 234));
        final var matches = new ArrayList<BoundaryFitMatch>();
        for (int i = 0; i < atlas.size(); i++) {
            matches.add(new BoundaryFitMatch("same-" + i, atlas.get(i), tissue.get(i),
                    BoundaryFitMatchOrigin.USER_PLACED, true));
        }
        final var request = request(atlas, tissue, matches);
        final var solver = new BoundaryWarpSolver();
        final var preview = solver.solveStrict(request, () -> false, BoundaryArcFitMode.CURRENT_BORDER);
        final var automatic = solver.solveAutomatic(request, () -> false, BoundaryArcFitMode.CURRENT_BORDER);
        // Runtime diagnostics include elapsed nanoseconds; compare exact geometry identity instead.
        assertEquals(preview.validatedWarp().diagnostics().contentSha256(),
                automatic.validatedWarp().diagnostics().contentSha256());
        for (int x = 0; x < 200; x += 7) for (int y = 0; y < 300; y += 7) {
            assertEquals(preview.validatedWarp().apply(SIDE, p(x, y)),
                    automatic.validatedWarp().apply(SIDE, p(x, y)));
        }
    }

    @Test
    void fullConcaveBorderAndItsCornersRemainFixedDuringInteriorDrag() {
        final var atlas =
                List.of(
                        p(100, 40),
                        p(40, 40),
                        p(40, 100),
                        p(65, 110),
                        p(40, 160),
                        p(40, 230),
                        p(100, 230));
        final var tissue =
                List.of(
                        p(100, 37),
                        p(34, 38),
                        p(32, 100),
                        p(58, 110),
                        p(36, 160),
                        p(35, 235),
                        p(100, 234));
        final var matches = new ArrayList<BoundaryFitMatch>();
        for (int i : new int[] {0, 1, 5, 6})
            matches.add(
                    new BoundaryFitMatch(
                            "p" + i,
                            atlas.get(i),
                            tissue.get(i),
                            BoundaryFitMatchOrigin.USER_PLACED,
                            true));
        final var request = request(atlas, tissue, matches);
        final var candidate = new BoundaryWarpSolver().solveStrict(request);
        assertEquals(1, candidate.safeStepFraction());
        assertTrue(
                BoundaryArcConstraints.maximumResidual(request, candidate.validatedWarp()) <= .5);
        for (var match : matches)
            assertPoint(
                    match.tissuePreviewPoint(),
                    candidate
                            .validatedWarp()
                            .apply(SIDE, request.baselineFor(match.id()).sourcePoint()));
        final var border = candidate.validatedWarp();
        final var controls = new ArrayList<>(border.controls());
        final var source = p(95, 130);
        final var target = border.apply(SIDE, source);
        controls.add(
                new ManualWarpControl(
                        "interior",
                        SIDE,
                        ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                        "interior",
                        source,
                        p(target.x() + 3, target.y() - 2)));
        final var changed =
                ManualHemisphereWarp2D.fitConstrained(
                        Optional.of(border),
                        controls,
                        border.constraints().withPinned("interior", true),
                        request.orientation(),
                        request.sectionMode(),
                        MID,
                        400,
                        300);
        assertPoint(p(target.x() + 3, target.y() - 2), changed.apply(SIDE, source));
        assertTrue(BoundaryArcConstraints.maximumResidual(request, changed) <= .5);
        for (var sample : BoundaryArcConstraints.auditSamples(request, changed))
            assertPoint(border.apply(SIDE, sample.source()), changed.apply(SIDE, sample.source()));
        assertEquals(changed, ManualHemisphereWarp2D.restore(changed.snapshot()));
    }

    private static BoundaryWarpRequest request(
            List<Point2D> atlas, List<Point2D> tissue, List<BoundaryFitMatch> matches) {
        String h = "a".repeat(64);
        return new BoundaryWarpRequest(
                0,
                SIDE,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.HALF,
                samples(atlas),
                samples(tissue),
                matches,
                List.of(),
                Optional.empty(),
                MID,
                400,
                300,
                new ManualWarpPrecondition(
                        h, h, Optional.empty(), false, Optional.empty(), Optional.empty()),
                h,
                h);
    }

    private static List<BoundaryFitSample> samples(List<Point2D> points) {
        return points.stream().map(p -> new BoundaryFitSample(p, p(-1, 0))).toList();
    }

    private static Point2D p(double x, double y) {
        return new Point2D(x, y);
    }

    private static void assertPoint(Point2D a, Point2D b) {
        assertEquals(a.x(), b.x(), 1e-6);
        assertEquals(a.y(), b.y(), 1e-6);
    }
}
