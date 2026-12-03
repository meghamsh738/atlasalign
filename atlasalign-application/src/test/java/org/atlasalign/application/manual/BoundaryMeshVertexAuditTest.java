package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

/** Focused regression for a non-contour mesh vertex lying on an audited arc. */
class BoundaryMeshVertexAuditTest {
    private static final ManualHemisphereWarp2D.AtlasSide SIDE =
            ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final String HASH = "a".repeat(64);

    @Test
    void auditIncludesAnInteriorMeshVertexKinkOnAStraightArc() {
        final Point2D first = point(40, 40);
        final Point2D last = point(40, 200);
        final Point2D kink = point(40, 113.17);
        final var candidate =
                ManualHemisphereWarp2D.fit(
                        List.of(
                                control("first", first, first),
                                control("last", last, last),
                                control("kink", kink, point(39, 113.17)),
                                control("inside", point(120, 120), point(120, 120))),
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.FULL,
                        new ManualHemisphereWarp2D.MidlineSegment(
                                point(199.5, 0), point(199.5, 299)),
                        400,
                        300);
        final var request =
                new BoundaryWarpRequest(
                        1,
                        SIDE,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.FULL,
                        samples(List.of(first, last)),
                        samples(List.of(first, last, point(180, 200), point(180, 40))),
                        List.of(
                                new BoundaryFitMatch(
                                        "first", first, first,
                                        BoundaryFitMatchOrigin.USER_PLACED, true),
                                new BoundaryFitMatch(
                                        "last", last, last,
                                        BoundaryFitMatchOrigin.USER_PLACED, true)),
                        List.of(),
                        Optional.empty(),
                        new ManualHemisphereWarp2D.MidlineSegment(
                                point(199.5, 0), point(199.5, 299)),
                        400,
                        300,
                        new ManualWarpPrecondition(
                                HASH, HASH, Optional.empty(), false, Optional.empty(), Optional.empty()),
                        HASH,
                        HASH);

        assertEquals(1.0, BoundaryArcConstraints.maximumResidual(request, candidate), 1e-8);
        assertTrue(
                BoundaryArcConstraints.auditSamples(request, candidate).stream()
                        .anyMatch(sample -> distance(sample.source(), kink) < 1e-8));
    }

    private static ManualWarpControl control(String id, Point2D source, Point2D target) {
        return new ManualWarpControl(
                id,
                SIDE,
                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                "audit-kink",
                source,
                target);
    }

    private static List<BoundaryFitSample> samples(List<Point2D> points) {
        return points.stream().map(point -> new BoundaryFitSample(point, point(-1, 0))).toList();
    }

    private static Point2D point(double x, double y) {
        return new Point2D(x, y);
    }

    private static double distance(Point2D first, Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }
}
