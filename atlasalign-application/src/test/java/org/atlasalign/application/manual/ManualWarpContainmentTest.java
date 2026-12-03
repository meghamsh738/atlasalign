package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualWarpContainmentTest {
    @Test
    void relaxationShortcutPreservesTheOriginalInclusivePredicateAndFailures() throws Exception {
        Method original = predicate("containsInclusive");
        Method optimized = predicate("containsDuringRelaxation");
        List<List<Point2D>> polygons = new ArrayList<>();
        polygons.add(List.of());
        polygons.add(List.of(new Point2D(0, 0)));
        polygons.add(List.of(new Point2D(0, 0), new Point2D(10, 0)));
        polygons.add(List.of(new Point2D(-20, -10), new Point2D(30, -10),
                new Point2D(30, 40), new Point2D(-20, 40)));
        polygons.add(List.of(new Point2D(0, 0), new Point2D(30, 0), new Point2D(30, 10),
                new Point2D(10, 10), new Point2D(10, 30), new Point2D(0, 30)));
        for (double scale : new double[] {1e-15, 1e80, 1e100, 1e101, 1e150, 1e300}) {
            polygons.add(List.of(new Point2D(-scale, -scale), new Point2D(scale, -scale),
                    new Point2D(scale, scale), new Point2D(-scale, scale)));
        }
        var random = new Random(18791);
        for (var polygon : polygons) {
            List<Point2D> points = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                points.add(new Point2D(random.nextDouble() * 160 - 80,
                        random.nextDouble() * 160 - 80));
            }
            for (var vertex : polygon) {
                for (double dx : new double[] {0, -2e-7, -1e-7, -.5e-7, .5e-7, 1e-7, 2e-7}) {
                    for (double dy : new double[] {0, -1e-7, 1e-7}) {
                        points.add(new Point2D(vertex.x() + dx, vertex.y() + dy));
                    }
                }
            }
            for (double value : new double[] {-Double.MAX_VALUE, -1e300, -1e101,
                    -1e100, 0, 1e100, 1e101, 1e300, Double.MAX_VALUE}) {
                points.add(new Point2D(value, value));
            }
            for (var point : points) {
                assertEquals(outcome(original, polygon, point), outcome(optimized, polygon, point),
                        () -> "Containment changed at " + point + " in " + polygon);
            }
        }
    }

    private static Method predicate(String name) throws Exception {
        Method method = ManualHemisphereWarp2D.class.getDeclaredMethod(name, List.class, Point2D.class);
        method.setAccessible(true);
        return method;
    }

    private static Object outcome(Method method, List<Point2D> polygon, Point2D point) throws Exception {
        try { return method.invoke(null, polygon, point); }
        catch (InvocationTargetException error) { return error.getTargetException().getClass(); }
    }
}
