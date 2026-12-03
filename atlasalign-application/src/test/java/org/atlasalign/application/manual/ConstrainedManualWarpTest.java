package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ConstrainedManualWarpTest {
    private static final ManualHemisphereWarp2D.AtlasSide LEFT =
            ManualHemisphereWarp2D.AtlasSide.LEFT;
    private static final AtlasOrientation ORIENTATION =
            AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT;
    private static final ManualHemisphereWarp2D.MidlineSegment MIDLINE =
            new ManualHemisphereWarp2D.MidlineSegment(new Point2D(200, 0), new Point2D(200, 299));

    @Test
    void exactNonuniformMovesAdvectFreeHandlesAndKeepPinnedPoints() {
        final var initial = fit(Optional.empty(), grid(), Set.of());
        final var moved = moved(initial.controls(), "g5", new Point2D(82, 105));
        final var result = fit(Optional.of(initial), moved, Set.of("g5", "g10"));
        assertPoint(new Point2D(82, 105), result.apply(LEFT, moved.get(5).sourcePoint()));
        assertPoint(
                initial.controls().get(10).targetPoint(), result.controls().get(10).targetPoint());
        assertTrue(
                result.controls().stream()
                        .anyMatch(
                                c ->
                                        !result.anchored(c.id())
                                                && Math.hypot(
                                                                c.targetPoint().x()
                                                                        - c.sourcePoint().x(),
                                                                c.targetPoint().y()
                                                                        - c.sourcePoint().y())
                                                        > 0.01));
        assertEquals(
                new Point2D(250, 130),
                result.apply(ManualHemisphereWarp2D.AtlasSide.RIGHT, new Point2D(250, 130)));
        assertEquals(new Point2D(200, 130), result.apply(new Point2D(200, 130)));
        assertEquals(
                ManualHemisphereWarp2D.FLEXIBLE_ALGORITHM_REVISION, result.algorithmRevision());
        assertEquals(ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING, result.validationPolicy());
        final var restored = ManualHemisphereWarp2D.restore(result.snapshot());
        assertEquals(result, restored);
        assertEquals(result.constraints(), restored.constraints());
        for (int x = 10; x < 190; x += 17)
            for (int y = 10; y < 290; y += 23) {
                final var p = new Point2D(x, y);
                assertEquals(result.apply(LEFT, p), restored.apply(LEFT, p));
                assertPoint(p, restored.inverse(LEFT, restored.apply(LEFT, p)));
            }
    }

    @Test
    void exactCornerCanStraightenWithoutCollapsingAnAffinePatch() {
        final var sources =
                List.of(
                        new Point2D(66.037, 68.096),
                        new Point2D(76.697, 65.163),
                        new Point2D(73.223, 68.096));
        final var targets = List.of(new Point2D(65, 31), new Point2D(78, 31), new Point2D(73, 31));
        final var controls = new ArrayList<>(grid());
        for (int i = 0; i < sources.size(); i++) {
            controls.add(
                    new ManualWarpControl(
                            "corner-" + i,
                            LEFT,
                            ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                            "corner",
                            sources.get(i),
                            sources.get(i)));
        }
        final var prior = fit(Optional.empty(), controls, Set.of());
        var requested = prior.controls();
        for (int i = 0; i < targets.size(); i++)
            requested = moved(requested, "corner-" + i, targets.get(i));

        final var result =
                fit(Optional.of(prior), requested, Set.of("corner-0", "corner-1", "corner-2"));

        for (int i = 0; i < sources.size(); i++) {
            assertPoint(targets.get(i), result.apply(LEFT, sources.get(i)));
            assertTrue(result.anchored("corner-" + i));
        }
        for (int x = 8; x < 194; x += 13)
            for (int y = 8; y < 294; y += 17) {
                final var point = new Point2D(x, y);
                assertPoint(point, result.inverse(LEFT, result.apply(LEFT, point)));
            }
        // Recompute the complete piecewise-affine geometry independently
        // from saved coordinates instead of relying on the solver's report.
        for (final var side : result.snapshot().sides())
            for (final var triangle : side.triangles()) {
                final var a = side.vertices().get(triangle.a());
                final var b = side.vertices().get(triangle.b());
                final var c = side.vertices().get(triangle.c());
                final double bx = b.source().x() - a.source().x(),
                        by = b.source().y() - a.source().y();
                final double cx = c.source().x() - a.source().x(),
                        cy = c.source().y() - a.source().y();
                final double sourceDet = bx * cy - cx * by;
                assertTrue(Math.abs(sourceDet) > 1e-10, "source patches must be nondegenerate");
                final double tx = bx + b.displacementX() - a.displacementX();
                final double ty = by + b.displacementY() - a.displacementY();
                final double ux = cx + c.displacementX() - a.displacementX();
                final double uy = cy + c.displacementY() - a.displacementY();
                final double j00 = (tx * cy - ux * by) / sourceDet;
                final double j01 = (ux * bx - tx * cx) / sourceDet;
                final double j10 = (ty * cy - uy * by) / sourceDet;
                final double j11 = (uy * bx - ty * cx) / sourceDet;
                final double determinant = j00 * j11 - j01 * j10;
                final double sum = j00 * j00 + j01 * j01 + j10 * j10 + j11 * j11;
                final double discriminant =
                        Math.sqrt(Math.max(0, sum * sum - 4 * determinant * determinant));
                final double maximum = Math.sqrt(Math.max(0, (sum + discriminant) / 2));
                final double minimum = Math.abs(determinant) / maximum;
                assertTrue(Double.isFinite(determinant) && determinant > 0, "fold at " + triangle);
                assertTrue(tx * uy - ux * ty > 1e-10, "collapsed triangle at " + triangle);
                assertTrue(Double.isFinite(minimum) && minimum > 0, "singular patch at " + triangle);
                assertTrue(Double.isFinite(maximum) && Double.isFinite(maximum / minimum),
                        "non-finite distortion at " + triangle);
            }
        assertFalse(result.distortionWarnings().isEmpty(), "strong distortion must remain visible to the reviewer");
    }

    @Test
    void interiorRefinementRetainsTheCompleteAcceptedBorderChain() {
        final var atlas =
                List.of(
                        new Point2D(100, 40),
                        new Point2D(40, 40),
                        new Point2D(40, 100),
                        new Point2D(65, 110),
                        new Point2D(40, 160),
                        new Point2D(40, 230),
                        new Point2D(100, 230));
        final var tissue =
                List.of(
                        new Point2D(100, 37),
                        new Point2D(34, 38),
                        new Point2D(32, 100),
                        new Point2D(58, 110),
                        new Point2D(36, 160),
                        new Point2D(35, 235),
                        new Point2D(100, 234));
        final var matches = new ArrayList<BoundaryFitMatch>();
        for (int index : new int[] {0, 1, 5, 6})
            matches.add(
                    new BoundaryFitMatch(
                            "p" + index,
                            atlas.get(index),
                            tissue.get(index),
                            BoundaryFitMatchOrigin.USER_PLACED,
                            true));
        final var request =
                new BoundaryWarpRequest(
                        0,
                        LEFT,
                        ORIENTATION,
                        ReviewSectionMode.HALF,
                        boundarySamples(atlas),
                        boundarySamples(tissue),
                        matches,
                        List.of(),
                        Optional.empty(),
                        MIDLINE,
                        400,
                        300,
                        new ManualWarpPrecondition(
                                "a".repeat(64),
                                "a".repeat(64),
                                Optional.empty(),
                                false,
                                Optional.empty(),
                                Optional.empty()),
                        "a".repeat(64),
                        "a".repeat(64));
        final var acceptedBorder = new BoundaryWarpSolver().solveStrict(request).validatedWarp();
        final var retainedHandleSource = new Point2D(40, 70);
        final var withHandleControls = new ArrayList<>(acceptedBorder.controls());
        withHandleControls.add(
                new ManualWarpControl(
                        "free-retained-boundary-handle",
                        LEFT,
                        ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                        "free-retained-boundary-handle",
                        retainedHandleSource,
                        acceptedBorder.apply(LEFT, retainedHandleSource)));
        final var withHandle =
                ManualHemisphereWarp2D.fitConstrained(
                        Optional.of(acceptedBorder),
                        withHandleControls,
                        acceptedBorder.constraints(),
                        ORIENTATION,
                        ReviewSectionMode.HALF,
                        MIDLINE,
                        400,
                        300);
        assertFalse(withHandle.anchored("free-retained-boundary-handle"));
        assertPoint(
                acceptedBorder.apply(LEFT, retainedHandleSource),
                withHandle.apply(LEFT, retainedHandleSource));
        for (final var sample : BoundaryArcConstraints.auditSamples(request, withHandle))
            assertPoint(
                    acceptedBorder.apply(LEFT, sample.source()),
                    withHandle.apply(LEFT, sample.source()));

        final var source = new Point2D(50, 130);
        final var baselineTarget = withHandle.apply(LEFT, source);
        final var controls = new ArrayList<>(withHandle.controls());
        controls.add(
                new ManualWarpControl(
                        "interior-retained-chain",
                        LEFT,
                        ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                        "interior-retained-chain",
                        source,
                        new Point2D(baselineTarget.x() + 3, baselineTarget.y() - 2)));

        final var changed =
                ManualHemisphereWarp2D.fitConstrained(
                        Optional.of(withHandle),
                        controls,
                        withHandle.constraints().withPinned("interior-retained-chain", true),
                        ORIENTATION,
                        ReviewSectionMode.HALF,
                        MIDLINE,
                        400,
                        300);

        final var retainedChain = BoundaryArcConstraints.auditSamples(request, changed);
        assertFalse(changed.anchored("free-retained-boundary-handle"));
        assertTrue(retainedChain.size() > matches.size(), "the audit must include the complete arc");
        assertTrue(
                retainedChain.stream()
                        .anyMatch(
                                sample ->
                                        matches.stream()
                                                .noneMatch(
                                                        match ->
                                                                request
                                                                        .baselineFor(match.id())
                                                                        .sourcePoint()
                                                                        .equals(sample.source()))),
                "the retained-chain audit must include non-endpoint samples");
        for (final var sample : retainedChain)
            assertPoint(
                    acceptedBorder.apply(LEFT, sample.source()),
                    changed.apply(LEFT, sample.source()));
        assertTrue(
                BoundaryArcConstraints.maximumResidual(request, changed)
                        <= BoundaryArcConstraints.OUTLINE_TOLERANCE);
    }

    @Test
    void explicitContourEdgesPreserveTheInstalledFieldWithoutRepeatedSubdivision() {
        final var initial = fit(Optional.empty(), grid(), Set.of());
        final var warped = fit(Optional.of(initial),
                moved(initial.controls(), "g5", new Point2D(84, 100)), Set.of("g5"));
        final var mesh = warped.snapshot().sides().get(0);
        final var t = mesh.triangles().stream().max(Comparator.comparingDouble(triangle -> {
            final var a=mesh.vertices().get(triangle.a()).source();
            final var b=mesh.vertices().get(triangle.b()).source();
            final var c=mesh.vertices().get(triangle.c()).source();
            return Math.abs((b.x()-a.x())*(c.y()-a.y())-(b.y()-a.y())*(c.x()-a.x()));
        })).orElseThrow();
        final var a=mesh.vertices().get(t.a()).source();
        final var b=mesh.vertices().get(t.b()).source();
        final var c=mesh.vertices().get(t.c()).source();
        final var chain=List.of(blend(a,b,c,.65,.2), blend(a,b,c,.2,.65),
                blend(a,b,c,.2,.2), blend(a,b,c,.45,.25));
        final var retained=ManualHemisphereWarp2D.retainBoundary(warped,LEFT,List.of(chain));
        for (int x=5;x<195;x+=7) for(int y=5;y<295;y+=11) {
            final var point=new Point2D(x,y);
            assertPoint(warped.apply(LEFT,point),retained.apply(LEFT,point));
            assertPoint(point,retained.inverse(LEFT,retained.apply(LEFT,point)));
        }
        final var result=retained.snapshot().sides().get(0);
        for(int i=1;i<chain.size();i++) {
            final var first=chain.get(i-1); final var last=chain.get(i);
            assertTrue(result.triangles().stream().anyMatch(triangle -> {
                final var points=List.of(result.vertices().get(triangle.a()).source(),
                        result.vertices().get(triangle.b()).source(),result.vertices().get(triangle.c()).source());
                return points.contains(first)&&points.contains(last);
            }), "every contour segment must be an explicit mesh edge");
        }
        assertEquals(retained,ManualHemisphereWarp2D.restore(retained.snapshot()));
    }

    private static Point2D blend(Point2D a,Point2D b,Point2D c,double first,double second) {
        return new Point2D(first*a.x()+second*b.x()+(1-first-second)*c.x(),
                first*a.y()+second*b.y()+(1-first-second)*c.y());
    }

    @Test
    void retainedArcAuditDoesNotFreezeTheInfiniteLineBeyondItsEndpoints() {
        final var initial=fit(Optional.empty(),grid(),Set.of());
        final var first=new Point2D(40,40);
        final var last=new Point2D(40,100);
        final var retained=ManualHemisphereWarp2D.retainBoundary(initial,LEFT,List.of(List.of(first,last)));
        final var controls=moved(retained.controls(),"g8",new Point2D(43,158));
        final var changed=ManualHemisphereWarp2D.fitConstrained(Optional.of(retained),controls,
                retained.constraints().withPinned("g8",true),ORIENTATION,ReviewSectionMode.HALF,
                MIDLINE,400,300);
        assertPoint(new Point2D(43,158),changed.apply(LEFT,new Point2D(40,160)));
        for(int y=40;y<=100;y++) assertPoint(new Point2D(40,y),changed.apply(LEFT,new Point2D(40,y)));
    }

    @Test
    void narrowTriangleLookupPrefersContainmentOverNeighborTolerance() throws Exception {
        final Class<?> triangle=Class.forName(ManualHemisphereWarp2D.class.getName()+"$Triangle");
        final var constructor=triangle.getDeclaredConstructor(int.class,int.class,int.class);
        constructor.setAccessible(true);
        final var right=constructor.newInstance(0,1,2);
        final var left=constructor.newInstance(3,0,2);
        final Class<?> index=Class.forName(ManualHemisphereWarp2D.class.getName()+"$TriangleSpatialIndex");
        final var source=index.getDeclaredMethod("source",List.class,List.class);
        source.setAccessible(true);
        final var lookup=source.invoke(null,List.of(new Point2D(0,0),new Point2D(.0001,0),
                new Point2D(0,.0001),new Point2D(-.0001,0)),List.of(right,left));
        final var locate=index.getDeclaredMethod("locate",Point2D.class); locate.setAccessible(true);
        assertEquals(left,locate.invoke(lookup,new Point2D(-.00002,.00002)));
        assertEquals(right,locate.invoke(lookup,new Point2D(.00002,.00002)));
        assertEquals(right,locate.invoke(lookup,new Point2D(0,.00005)));
    }

    @Test
    void addingAndReleasingHandlesPreservesEveryInstalledPatch() {
        final var initial = fit(Optional.empty(), grid(), Set.of());
        final var moved =
                fit(
                        Optional.of(initial),
                        moved(initial.controls(), "g5", new Point2D(84, 100)),
                        Set.of("g5"));
        final var released = fit(Optional.of(moved), moved.controls(), Set.of());
        assertNotEquals(moved, released, "Pin metadata belongs to history identity");
        final var controls = new ArrayList<>(released.controls());
        final var source = new Point2D(93.125, 137.875);
        controls.add(
                new ManualWarpControl(
                        "added",
                        LEFT,
                        ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                        "added",
                        source,
                        released.apply(LEFT, source)));
        final var added = fit(Optional.of(released), controls, Set.of());
        for (int x = 5; x < 195; x += 13)
            for (int y = 5; y < 295; y += 19) {
                final var point = new Point2D(x, y);
                assertPoint(moved.apply(LEFT, point), released.apply(LEFT, point));
                assertPoint(released.apply(LEFT, point), added.apply(LEFT, point));
            }
    }

    @Test
    void contradictoryOrCrossedTargetsNeverInstallAPartialResult() {
        final var initial = fit(Optional.empty(), grid(), Set.of());
        final var crossed =
                moved(
                        moved(initial.controls(), "g5", new Point2D(150, 240)),
                        "g6",
                        new Point2D(35, 40));
        final var pins =
                new HashSet<>(initial.controls().stream().map(ManualWarpControl::id).toList());
        assertThrows(
                IllegalArgumentException.class, () -> fit(Optional.of(initial), crossed, pins));
        assertTrue(
                initial.controls().stream().allMatch(c -> c.sourcePoint().equals(c.targetPoint())));
        assertEquals(initial, ManualHemisphereWarp2D.restore(initial.snapshot()));
    }

    @Test
    void oldSnapshotRemainsExactAndConstraintsCannotReferenceMissingControls() {
        final var legacy =
                ManualHemisphereWarp2D.fit(
                        grid(), ORIENTATION, ReviewSectionMode.HALF, MIDLINE, 400, 300);
        assertEquals(1, legacy.snapshot().formatVersion());
        assertEquals(legacy, ManualHemisphereWarp2D.restore(legacy.snapshot()));
        assertEquals(grid().size(), legacy.constraints().anchoredControlIds().size());
        final var adopted =
                fit(
                        Optional.of(legacy),
                        legacy.controls(),
                        legacy.constraints().anchoredControlIds());
        for (int x = 10; x < 190; x += 19)
            for (int y = 10; y < 290; y += 29)
                assertPoint(
                        legacy.apply(LEFT, new Point2D(x, y)),
                        adopted.apply(LEFT, new Point2D(x, y)));
        assertThrows(
                IllegalArgumentException.class,
                () -> fit(Optional.of(adopted), adopted.controls(), Set.of("missing")));
    }

    private static ManualHemisphereWarp2D fit(
            Optional<ManualHemisphereWarp2D> prior,
            List<ManualWarpControl> controls,
            Set<String> pins) {
        return ManualHemisphereWarp2D.fitConstrained(
                prior,
                controls,
                new ManualWarpConstraints(pins, List.of(), Set.of()),
                ORIENTATION,
                ReviewSectionMode.HALF,
                MIDLINE,
                400,
                300);
    }

    private static List<ManualWarpControl> grid() {
        final var result = new ArrayList<ManualWarpControl>();
        for (int y = 40; y <= 220; y += 60)
            for (int x = 40; x <= 160; x += 40) {
                final var p = new Point2D(x, y);
                result.add(
                        new ManualWarpControl(
                                "g" + result.size(),
                                LEFT,
                                ManualWarpControlOrigin.REGULAR_INTERIOR_GRID,
                                "grid",
                                p,
                                p));
            }
        return result;
    }

    private static List<BoundaryFitSample> boundarySamples(List<Point2D> points) {
        return points.stream()
                .map(point -> new BoundaryFitSample(point, new Point2D(-1, 0)))
                .toList();
    }

    private static List<ManualWarpControl> moved(
            List<ManualWarpControl> controls, String id, Point2D target) {
        return controls.stream()
                .map(
                        c ->
                                c.id().equals(id)
                                        ? new ManualWarpControl(
                                                c.id(),
                                                c.atlasSide(),
                                                c.origin(),
                                                c.groupId(),
                                                c.structureAcronym(),
                                                c.sourcePoint(),
                                                target)
                                        : c)
                .toList();
    }

    private static void assertPoint(Point2D expected, Point2D actual) {
        assertEquals(expected.x(), actual.x(), 1e-6);
        assertEquals(expected.y(), actual.y(), 1e-6);
    }
}
