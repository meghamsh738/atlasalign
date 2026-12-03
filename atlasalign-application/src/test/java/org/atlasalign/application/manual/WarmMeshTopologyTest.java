package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

/** The warm guide may be retriangulated only when both maps remain valid. */
class WarmMeshTopologyTest {
    private static final List<Point2D> GUIDE = List.of(
            new Point2D(0, 0), new Point2D(5, 5),
            new Point2D(0, 1), new Point2D(2, 0));

    @Test
    void improvesTheAchievedGuideWithoutReversingSourceTriangles() throws Exception {
        final var source = List.of(new Point2D(0, 0), new Point2D(5, 2),
                new Point2D(0, 4), new Point2D(4, 0));
        final var triangles = triangles();
        final var before = List.copyOf(triangles);
        condition(triangles, source);
        assertNotEquals(before, triangles, "The thin achieved fan should change its diagonal");
        assertPositive(triangles, source);
        assertPositive(triangles, GUIDE);
    }

    @Test
    void refusesAFlipAcrossAConcaveSourceQuadrilateral() throws Exception {
        final var source = List.of(new Point2D(0, 0), new Point2D(.5, .5),
                new Point2D(0, 4), new Point2D(4, 0));
        final var triangles = triangles();
        final var before = List.copyOf(triangles);
        condition(triangles, source);
        assertEquals(before, triangles);
        assertPositive(triangles, source);
        assertPositive(triangles, GUIDE);
    }

    @Test
    void refusesANumericallyDegenerateReplacement() throws Exception {
        final var source = List.of(new Point2D(0, 1e-14), new Point2D(0, 1),
                new Point2D(-1, 0), new Point2D(1, 0));
        final var triangles = triangles();
        final var before = List.copyOf(triangles);
        condition(triangles, source);
        assertEquals(before, triangles);
    }

    @Test
    void anOutlyingSourceExpandsOnlyItsEdgeAndKeepsPreviewSampling() throws Exception {
        final var domainType = Class.forName(ManualHemisphereWarp2D.class.getName() + "$Domain");
        final var domainFactory = domainType.getDeclaredMethod("disjoinedFlexible",
                int.class, int.class, ManualHemisphereWarp2D.MidlineSegment.class, List.class);
        domainFactory.setAccessible(true);
        final var meshType = Class.forName(ManualHemisphereWarp2D.class.getName() + "$MeshSide");
        final var build = meshType.getDeclaredMethod("buildTopology", domainType,
                List.class, double.class, int.class, int.class);
        build.setAccessible(true);
        final var midline = new ManualHemisphereWarp2D.MidlineSegment(
                new Point2D(199.5, 0), new Point2D(199.5, 299));
        for (double x : new double[]{-600, -8000}) {
            final var point = new Point2D(x, 150);
            final var control = new ManualWarpControl("outlier",
                    ManualHemisphereWarp2D.AtlasSide.LEFT,
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, "border",
                    point, new Point2D(80, 150));
            final var domain = domainFactory.invoke(null, 400, 300, midline, List.of(point));
            final var polygonAccessor = domainType.getDeclaredMethod("polygon");
            polygonAccessor.setAccessible(true);
            @SuppressWarnings("unchecked")
            final var polygon = (List<Point2D>) polygonAccessor.invoke(domain);
            assertEquals(419, polygon.stream().mapToDouble(Point2D::x).max().orElseThrow());
            assertEquals(-20, polygon.stream().mapToDouble(Point2D::y).min().orElseThrow());
            assertEquals(319, polygon.stream().mapToDouble(Point2D::y).max().orElseThrow());
            final var topology = build.invoke(null, domain, List.of(control), 500.0, 400, 300);
            final var verticesAccessor = topology.getClass().getDeclaredMethod("vertices");
            verticesAccessor.setAccessible(true);
            @SuppressWarnings("unchecked")
            final var vertices = (List<Point2D>) verticesAccessor.invoke(topology);
            final long inside = vertices.stream().filter(p -> p.x() >= 0 && p.x() < 400
                    && p.y() >= 0 && p.y() < 300).count();
            assertTrue(inside >= 500, "Expanded cage must retain its preview lattice: " + inside);
            assertTrue(vertices.size() < 1600, "Outlying geometry must not create an unbounded grid");
        }
    }

    private static ArrayList<Object> triangles() throws Exception {
        final var type = Class.forName(ManualHemisphereWarp2D.class.getName() + "$Triangle");
        final var constructor = type.getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true);
        return new ArrayList<>(List.of(constructor.newInstance(0, 1, 2),
                constructor.newInstance(1, 0, 3)));
    }

    private static void condition(List<Object> triangles, List<Point2D> source) throws Exception {
        final var method = ManualHemisphereWarp2D.class.getDeclaredMethod(
                "legalizeRequestedTopology", List.class, List.class, Set.class, List.class);
        method.setAccessible(true);
        method.invoke(null, triangles, GUIDE, Set.of(), source);
    }

    private static void assertPositive(List<Object> triangles, List<Point2D> points) throws Exception {
        for (var triangle : triangles) {
            final var indices = new int[3];
            for (int i = 0; i < 3; i++) {
                final var accessor = triangle.getClass().getDeclaredMethod(new String[]{"a", "b", "c"}[i]);
                accessor.setAccessible(true);
                indices[i] = (int) accessor.invoke(triangle);
            }
            final var a = points.get(indices[0]);
            final var b = points.get(indices[1]);
            final var c = points.get(indices[2]);
            assertTrue((b.x() - a.x()) * (c.y() - a.y())
                    - (b.y() - a.y()) * (c.x() - a.x()) > 1e-10);
        }
    }
}
