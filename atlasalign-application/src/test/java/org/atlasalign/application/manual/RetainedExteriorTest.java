package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;

class RetainedExteriorTest {
    private static final ManualHemisphereWarp2D.MidlineSegment SEAM =
            new ManualHemisphereWarp2D.MidlineSegment(new Point2D(200, 0), new Point2D(200, 299));
    private static final ManualHemisphereWarp2D.AtlasSide LEFT = ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final ManualHemisphereWarp2D.AtlasSide RIGHT = ManualHemisphereWarp2D.AtlasSide.RIGHT;

    @ParameterizedTest
    @EnumSource(ReviewSectionMode.class)
    void fullExteriorAndLowerConcavityStayFixedInBothOrientations(ReviewSectionMode mode) {
        for (var orientation : List.of(AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT)) {
            final var controls = grid(mode, orientation.reflected());
            final var paths = paths(mode, orientation.reflected());
            final var frozen = RetainedExterior.constraints(Optional.empty(),
                    new ManualWarpConstraints(Set.of(), List.of(), Set.of()), paths);
            final var initial = fit(Optional.empty(), controls, frozen, orientation, mode);
            RetainedExterior.audit(Optional.empty(), initial, paths);
            final var moving = initial.controls().stream().filter(c -> c.id().equals("l12")).findFirst().orElseThrow();
            final var target = new Point2D(moving.targetPoint().x() + 2, moving.targetPoint().y() - 2);
            final var pinned = initial.controls().stream().filter(c -> c.id().equals("l6")).findFirst().orElseThrow();
            final var requested = initial.controls().stream().map(c -> c.id().equals(moving.id())
                    ? copy(c, target) : c).toList();
            final var constraints = initial.constraints().withPinned(moving.id(), true).withPinned(pinned.id(), true);
            final var moved = fit(Optional.of(initial), requested, constraints, orientation, mode);
            RetainedExterior.audit(Optional.of(initial), moved, paths);
            assertPoint(target, moved.apply(LEFT, moving.sourcePoint()));
            assertPoint(pinned.targetPoint(), moved.apply(LEFT, pinned.sourcePoint()));
            for (int y = 10; y < 290; y += 13) assertPoint(new Point2D(200, y), moved.apply(new Point2D(200, y)));
            if (mode != ReviewSectionMode.HALF) {
                for (var control : initial.manualControls(RIGHT))
                    assertPoint(control.targetPoint(), moved.apply(RIGHT, control.sourcePoint()));
            }
            // Sample independently of generated anchors, including the lower concave rim.
            for (var path : paths) for (int segment = 0; segment < path.sources().size(); segment++) {
                final var a = path.sources().get(segment);
                final var b = path.sources().get((segment + 1) % path.sources().size());
                for (int sample = 0; sample <= 37; sample++) {
                    final double t = sample / 37.0;
                    final var point = new Point2D(a.x() + t * (b.x() - a.x()), a.y() + t * (b.y() - a.y()));
                    assertPoint(initial.apply(path.side(), point), moved.apply(path.side(), point));
                }
            }
            assertEquals(moved, ManualHemisphereWarp2D.restore(moved.snapshot()));
        }
    }

    @Test
    void disconnectedArcsAreAuditedSeparatelyAndCancellationReturnsNoCandidate() {
        final var paths = List.of(new RetainedExterior.Path(LEFT,
                List.of(new Point2D(25, 25), new Point2D(100, 25)), false),
                new RetainedExterior.Path(LEFT,
                        List.of(new Point2D(25, 250), new Point2D(100, 250)), false));
        final var controls = grid(ReviewSectionMode.HALF, false);
        final var frozen = RetainedExterior.constraints(Optional.empty(),
                new ManualWarpConstraints(Set.of(), List.of(), Set.of()), paths);
        assertEquals(4, frozen.boundaryAnchors().size(), "There must be no anchors across the gap");
        final var initial = RetainedExterior.fit(Optional.empty(), controls, frozen,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                SEAM, 400, 300, paths, () -> false);
        assertThrows(CancellationException.class, () -> ManualHemisphereWarp2D.fitConstrained(
                Optional.of(initial), initial.controls(), initial.constraints(), initial.orientation(),
                ReviewSectionMode.HALF, SEAM, 400, 300, 0, BoundaryArcConstraints.none(), () -> true));
        assertEquals(initial, ManualHemisphereWarp2D.restore(initial.snapshot()));
    }

    private static List<ManualWarpControl> grid(ReviewSectionMode mode, boolean reflected) {
        final List<ManualWarpControl> result = new ArrayList<>();
        for (var side : mode == ReviewSectionMode.HALF ? List.of(LEFT) : List.of(LEFT, RIGHT)) {
            int id = 0;
            for (int y : new int[]{60, 105, 150, 195}) for (int x : new int[]{45, 65, 85, 105, 125, 145}) {
                final boolean imageRight = (side == RIGHT) != reflected;
                final var source = new Point2D(imageRight ? 400 - x : x, y);
                result.add(new ManualWarpControl((side == LEFT ? "l" : "r") + id++, side,
                        ManualWarpControlOrigin.REGULAR_INTERIOR_GRID, "regular-interior-grid", source, source));
            }
        }
        return result;
    }

    private static List<RetainedExterior.Path> paths(ReviewSectionMode mode, boolean reflected) {
        final List<RetainedExterior.Path> result = new ArrayList<>();
        for (var side : mode == ReviewSectionMode.HALF ? List.of(LEFT) : List.of(LEFT, RIGHT)) {
            final boolean imageRight = (side == RIGHT) != reflected;
            final var points = List.of(new Point2D(20, 20), new Point2D(175, 20), new Point2D(180, 150),
                    new Point2D(160, 275), new Point2D(110, 255), new Point2D(90, 235),
                    new Point2D(60, 260), new Point2D(20, 275));
            result.add(new RetainedExterior.Path(side, points.stream()
                    .map(p -> imageRight ? new Point2D(400 - p.x(), p.y()) : p).toList(), true));
        }
        return result;
    }

    private static ManualWarpControl copy(ManualWarpControl c, Point2D target) {
        return new ManualWarpControl(c.id(), c.atlasSide(), c.origin(), c.groupId(), c.structureAcronym(), c.sourcePoint(), target);
    }

    private static ManualHemisphereWarp2D fit(Optional<ManualHemisphereWarp2D> prior,
            List<ManualWarpControl> controls, ManualWarpConstraints constraints,
            AtlasOrientation orientation, ReviewSectionMode mode) {
        return RetainedExterior.fit(prior, controls, constraints, orientation, mode, SEAM, 400, 300,
                paths(mode, orientation.reflected()), () -> false);
    }

    private static void assertPoint(Point2D expected, Point2D actual) {
        assertEquals(expected.x(), actual.x(), RetainedExterior.MAXIMUM_MOVEMENT);
        assertEquals(expected.y(), actual.y(), RetainedExterior.MAXIMUM_MOVEMENT);
    }
}
