package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class FlexibleManualWarpTest {
    private static final ManualHemisphereWarp2D.MidlineSegment MIDLINE =
            new ManualHemisphereWarp2D.MidlineSegment(new Point2D(199.5, 0), new Point2D(199.5, 299));

    @Test
    void allFortyEightBilateralPointsAndSmoothArcsFitWithoutExclusions() {
        Optional<ManualHemisphereWarp2D> prior = Optional.empty();
        final var requests = new ArrayList<BoundaryWarpRequest>();
        for (var side : ManualHemisphereWarp2D.AtlasSide.values()) {
            final double center = side == ManualHemisphereWarp2D.AtlasSide.LEFT ? 100 : 300;
            final var atlas = new ArrayList<BoundaryFitSample>();
            final var tissue = new ArrayList<BoundaryFitSample>();
            final var matches = new ArrayList<BoundaryFitMatch>();
            for (int i = 0; i < 96; i++) {
                final double angle = 2 * Math.PI * i / 96;
                final var normal = new Point2D(Math.cos(angle), Math.sin(angle));
                final var source = new Point2D(center + 72 * normal.x(), 150 + 118 * normal.y());
                final var target = new Point2D(center + 77 * normal.x(), 150 + 121 * normal.y());
                atlas.add(new BoundaryFitSample(source, normal));
                tissue.add(new BoundaryFitSample(target, normal));
                if (i % 4 == 0) matches.add(new BoundaryFitMatch(side + "-" + i, source, target,
                        BoundaryFitMatchOrigin.USER_PLACED, true));
            }
            final String hash = "a".repeat(64);
            final var request = new BoundaryWarpRequest(0, side,
                    AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.FULL,
                    atlas, tissue, matches, prior.map(ManualHemisphereWarp2D::controls).orElse(List.of()),
                    prior, MIDLINE, 400, 300,
                    new ManualWarpPrecondition(hash, hash, Optional.empty(), false,
                            Optional.empty(), Optional.empty()), hash, hash);
            final var candidate = new BoundaryWarpSolver().solveStrict(request, () -> false,
                    BoundaryArcFitMode.CURRENT_BORDER);
            assertEquals(1, candidate.safeStepFraction());
            assertEquals(24, candidate.includedMatchCount());
            requests.add(request);
            prior = Optional.of(candidate.validatedWarp());
        }
        final var complete = prior.orElseThrow();
        assertEquals(48, complete.controls().size());
        for (var request : requests) {
            assertTrue(BoundaryArcConstraints.maximumResidual(request, complete,
                    BoundaryArcFitMode.CURRENT_BORDER) <= .5);
            for (var match : request.matches()) assertPoint(match.tissuePreviewPoint(),
                    complete.apply(request.targetSide(), request.baselineFor(match.id()).sourcePoint()));
        }
    }

    @Test
    void strongCompressionAndExpansionReachEveryEndpointAndReportWarnings() {
        for (double[] scale : List.of(new double[]{.1, 1}, new double[]{3.8, 3.8})) {
            final var controls = rectangle(ManualHemisphereWarp2D.AtlasSide.LEFT, 100, scale[0], scale[1]);
            final var warp = fit(controls, AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                    ReviewSectionMode.FULL);
            assertEquals(ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING, warp.validationPolicy());
            assertFalse(warp.distortionWarnings().isEmpty());
            assertTrue(warp.distortionWarnings().stream().allMatch(warning -> warning.meshLocation().isPresent()));
            for (var warning : warp.distortionWarnings()) {
                if (warning.gate() == ManualWarpSafetyGate.DETERMINANT) {
                    var originalPoint = warp.inverse(warning.affectedSide().orElseThrow(),
                            warning.meshLocation().orElseThrow());
                    assertEquals(warning.measuredValue().orElseThrow(), warp.jacobian(originalPoint).determinant(), 1e-8);
                }
            }
            assertTrue(warp.diagnostics().minimumJacobianDeterminant() > 0);
            for (var c : controls) {
                assertPoint(c.targetPoint(), warp.apply(c.atlasSide(), c.sourcePoint()));
                assertPoint(c.sourcePoint(), warp.inverse(c.atlasSide(), c.targetPoint()));
            }
            final var saved = warp.snapshot();
            assertEquals(3, saved.formatVersion());
            assertEquals(ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING, saved.validationPolicy());
            final var restored = ManualHemisphereWarp2D.restore(saved);
            assertEquals(saved, restored.snapshot(), "Restoration must never refit a saved mesh");
            assertEquals(warp.distortionWarnings(), restored.distortionWarnings());
        }
    }

    @Test
    void freshFlexibleFitExpandsToFiniteOffPreviewControlsWithoutCrossingJoinedSeam() {
        final var controls = List.of(
                new ManualWarpControl("outer-1", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(70, -80), new Point2D(70, -70)),
                new ManualWarpControl("outer-2", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(130, -80), new Point2D(130, -70)),
                new ManualWarpControl("outer-3", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(130, 240), new Point2D(130, 250)),
                new ManualWarpControl("outer-4", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(70, 240), new Point2D(70, 250)));
        final var warp = ManualHemisphereWarp2D.fitConstrained(Optional.empty(), controls,
                ManualWarpConstraints.legacy(controls),
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.HALF, MIDLINE, 400, 300);

        assertEquals(ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING, warp.validationPolicy());
        assertTrue(warp.diagnostics().minimumJacobianDeterminant() > 0);
        for (final var control : controls)
            assertPoint(control.targetPoint(), warp.apply(control.atlasSide(), control.sourcePoint()));
        assertPoint(new Point2D(199.5, 150), warp.apply(new Point2D(199.5, 150)));

        final var oppositeSide = List.of(
                new ManualWarpControl("wrong-1", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(230, -80), new Point2D(230, -70)),
                new ManualWarpControl("wrong-2", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(260, -80), new Point2D(260, -70)),
                new ManualWarpControl("wrong-3", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(260, 240), new Point2D(260, 250)),
                new ManualWarpControl("wrong-4", ManualHemisphereWarp2D.AtlasSide.LEFT,
                        ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "setup",
                        new Point2D(230, 240), new Point2D(230, 250)));
        assertThrows(ManualWarpException.class, () -> ManualHemisphereWarp2D.fitConstrained(
                Optional.empty(), oppositeSide, ManualWarpConstraints.legacy(oppositeSide),
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.HALF, MIDLINE, 400, 300));
    }

    @Test
    void reflectedFullHalfAndDisjoinedFitsKeepAnatomicalSidesAndExactTargets() {
        for (var mode : ReviewSectionMode.values()) {
            final var controls = new ArrayList<>(rectangle(ManualHemisphereWarp2D.AtlasSide.LEFT, 300, .15, 1));
            if (mode != ReviewSectionMode.HALF)
                controls.addAll(rectangle(ManualHemisphereWarp2D.AtlasSide.RIGHT, 100, .15, 1));
            final var warp = fit(controls, AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT, mode);
            for (var c : controls) assertPoint(c.targetPoint(), warp.apply(c.atlasSide(), c.sourcePoint()));
            assertPoint(new Point2D(199.5, 150), warp.apply(new Point2D(199.5, 150)));
            assertEquals(warp.snapshot(), ManualHemisphereWarp2D.restore(warp.snapshot()).snapshot());
        }
    }

    @Test
    void contradictoryEndpointsFailWithoutChangingThePriorMesh() {
        final var original = rectangle(ManualHemisphereWarp2D.AtlasSide.LEFT, 100, 1, 1);
        final var prior = fit(original, AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL);
        final var before = prior.snapshot();
        final var impossible = original.stream().map(c -> new ManualWarpControl(c.id(), c.atlasSide(), c.origin(), c.groupId(), c.sourcePoint(), new Point2D(100, 150))).toList();
        assertThrows(IllegalArgumentException.class, () -> ManualHemisphereWarp2D.fitConstrained(
                Optional.of(prior), impossible, ManualWarpConstraints.legacy(impossible),
                prior.orientation(), prior.reviewSectionMode(), MIDLINE, 400, 300));
        assertEquals(before, prior.snapshot());
    }

    private static ManualHemisphereWarp2D fit(List<ManualWarpControl> controls,
            AtlasOrientation orientation, ReviewSectionMode mode) {
        try {
            return ManualHemisphereWarp2D.fitConstrained(Optional.empty(), controls,
                    ManualWarpConstraints.legacy(controls), orientation, mode, MIDLINE, 400, 300);
        } catch (ManualWarpException failure) {
            throw new AssertionError(failure.technicalDetail(), failure);
        }
    }

    private static List<ManualWarpControl> rectangle(ManualHemisphereWarp2D.AtlasSide side,
            double center, double sx, double sy) {
        final var result = new ArrayList<ManualWarpControl>();
        for (double[] offset : List.of(new double[]{-20, -30}, new double[]{20, -30},
                new double[]{20, 30}, new double[]{-20, 30})) {
            result.add(new ManualWarpControl(side + "-" + result.size(), side,
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "border",
                    new Point2D(center + offset[0], 150 + offset[1]),
                    new Point2D(center + sx * offset[0], 150 + sy * offset[1])));
        }
        return List.copyOf(result);
    }

    private static void assertPoint(Point2D expected, Point2D actual) {
        assertEquals(expected.x(), actual.x(), 1e-6);
        assertEquals(expected.y(), actual.y(), 1e-6);
    }
}
