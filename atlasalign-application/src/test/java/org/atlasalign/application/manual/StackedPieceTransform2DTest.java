package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class StackedPieceTransform2DTest {

    @Test
    void rowBandsMapPieceEdgesRoundTripAndUseTranslationTails() {
        final StackedPieceTransform2D transform = rowTransform();

        assertEquals(CoordinateSpace2D.PREVIEW_PIXEL,
                transform.sourceSpace());
        assertEquals(CoordinateSpace2D.PREVIEW_PIXEL,
                transform.destinationSpace());
        assertEquals(200, transform.previewWidth());
        assertEquals(120, transform.previewHeight());
        assertEquals(new ReviewedOutlineTransform2D.MidlineEndpoints(
                        p(78, 8), p(100, 100)),
                transform.hemisphereMidline());

        for (final StackedPieceTransform2D.Band band : transform.bands()) {
            final double sourceLeft = band.sourceCenterX()
                    - band.sourceWidth() / 2.0;
            final double sourceRight = band.sourceCenterX()
                    + band.sourceWidth() / 2.0;
            final double targetLeft = band.targetCenterX()
                    - band.targetWidth() / 2.0;
            final double targetRight = band.targetCenterX()
                    + band.targetWidth() / 2.0;
            assertPoint(p(targetLeft, band.targetY()),
                    transform.apply(p(sourceLeft, band.sourceY())), 1e-9);
            assertPoint(p(targetRight, band.targetY()),
                    transform.apply(p(sourceRight, band.sourceY())), 1e-9);
        }

        for (double y = -20.0; y <= 130.0; y += 2.5) {
            for (double x = -30.0; x <= 230.0; x += 20.0) {
                final Point2D source = p(x, y);
                assertPoint(source, transform.inverse(transform.apply(source)),
                        1e-8);
            }
        }

        final Point2D above = transform.apply(p(30, -10));
        final Point2D below = transform.apply(p(30, 110));
        assertEquals(-12.0, above.y(), 1e-10);
        assertEquals(120.0, below.y(), 1e-10);
        assertTrue(transform.apply(p(-20, 40)).x()
                < transform.apply(p(200, 40)).x());
    }

    @Test
    void columnRefinementIsMonotoneReversibleAndClampedBeyondColumns() {
        final List<StackedPieceTransform2D.Column> columns = List.of(
                new StackedPieceTransform2D.Column(40,
                        List.of(8.0, 28.0, 65.0, 92.0),
                        List.of(12.0, 34.0, 68.0, 98.0)),
                new StackedPieceTransform2D.Column(160,
                        List.of(5.0, 35.0, 70.0, 100.0),
                        List.of(9.0, 33.0, 77.0, 104.0)));
        final StackedPieceTransform2D transform = new StackedPieceTransform2D(
                200, 120, rowTransform().bands(), columns);

        assertEquals(columns, transform.columns());
        for (double x : new double[] {-20.0, 40.0, 75.0, 130.0, 160.0,
                220.0}) {
            double previousY = Double.NEGATIVE_INFINITY;
            for (double y = -10.0; y <= 130.0; y += 1.0) {
                final Point2D source = p(x, y);
                final Point2D target = transform.apply(source);
                assertTrue(target.y() > previousY,
                        "Column refinement must remain strictly increasing in Y");
                assertPoint(source, transform.inverse(target), 1e-8);
                previousY = target.y();
            }
        }
        assertNotEquals(rowTransform().contentSha256(),
                transform.contentSha256());
    }

    @Test
    void hemisphereMidlineEndpointsIncludeColumnRefinement() {
        final List<Double> sourceKnots = List.of(0.0, 20.0, 80.0, 110.0);
        final List<Double> targetKnots = List.of(3.0, 23.0, 83.0, 113.0);
        final StackedPieceTransform2D transform = new StackedPieceTransform2D(
                200, 120, rowTransform().bands(), List.of(
                        new StackedPieceTransform2D.Column(
                                40, sourceKnots, targetKnots),
                        new StackedPieceTransform2D.Column(
                                160, sourceKnots, targetKnots)));

        final ReviewedOutlineTransform2D.MidlineEndpoints expected =
                new ReviewedOutlineTransform2D.MidlineEndpoints(
                        p(78, 11), p(100, 103));
        assertEquals(expected, transform.hemisphereMidline());
        assertEquals(expected.dorsal(), transform.apply(p(80, 10)));
        assertEquals(expected.ventral(), transform.apply(p(85, 90)));
    }

    @Test
    void pathMappingSamplesCollinearSegmentsAcrossRowsAndColumns() {
        final StackedPieceTransform2D transform = new StackedPieceTransform2D(
                200, 120, rowTransform().bands(), List.of(
                        new StackedPieceTransform2D.Column(40,
                                List.of(8.0, 28.0, 65.0, 92.0),
                                List.of(12.0, 34.0, 68.0, 98.0)),
                        new StackedPieceTransform2D.Column(160,
                                List.of(5.0, 35.0, 70.0, 100.0),
                                List.of(9.0, 33.0, 77.0, 104.0))));
        final Point2D sourceStart = p(25, 5);
        final Point2D sourceEnd = p(175, 115);

        final List<Point2D> mapped = transform.mapPath(
                List.of(sourceStart, sourceEnd), false);

        assertTrue(mapped.size() > 2,
                "A straight input crossing several fitted bands must retain mapped bends");
        assertPoint(transform.apply(sourceStart), mapped.get(0), 1e-9);
        assertPoint(transform.apply(sourceEnd),
                mapped.get(mapped.size() - 1), 1e-9);
        double maximumPathError = 0.0;
        for (int sample = 0; sample <= 200; sample++) {
            final double fraction = sample / 200.0;
            final Point2D source = p(
                    sourceStart.x() + fraction
                            * (sourceEnd.x() - sourceStart.x()),
                    sourceStart.y() + fraction
                            * (sourceEnd.y() - sourceStart.y()));
            maximumPathError = Math.max(maximumPathError,
                    distanceToPolyline(transform.apply(source), mapped));
        }
        assertTrue(maximumPathError <= 0.251,
                "Path sampling must stay within its chord-error limit");

        final StackedPieceTransform2D identity = new StackedPieceTransform2D(
                200, 120, List.of(
                        new StackedPieceTransform2D.Band(
                                0, 100, 100, 0, 100, 100),
                        new StackedPieceTransform2D.Band(
                                119, 100, 100, 119, 100, 100)),
                List.of(new StackedPieceTransform2D.Column(0,
                                List.of(5.0, 25.0, 70.0, 110.0),
                                List.of(5.0, 25.0, 70.0, 110.0)),
                        new StackedPieceTransform2D.Column(199,
                                List.of(5.0, 25.0, 70.0, 110.0),
                                List.of(5.0, 25.0, 70.0, 110.0))));
        assertEquals(List.of(p(10, 10), p(180, 100)), identity.mapPath(
                List.of(p(10, 10), p(180, 100)), false));
        final List<Point2D> closed = identity.mapPath(List.of(
                p(20, 20), p(100, 20), p(60, 90), p(20, 20)), true);
        assertEquals(3, closed.size());
        assertNotEquals(closed.get(0), closed.get(closed.size() - 1));
    }

    @Test
    void transformIdentityIsCanonicalAndValidationRejectsUnsafeGeometry() {
        final StackedPieceTransform2D first = rowTransform();
        final StackedPieceTransform2D replay = rowTransform();
        assertEquals(first, replay);
        assertEquals(first.hashCode(), replay.hashCode());
        assertEquals(first.contentSha256(), replay.contentSha256());
        assertEquals(64, first.contentSha256().length());
        assertTrue(first.contentSha256().matches("[0-9a-f]{64}"));
        assertEquals(first, new StackedPieceTransform2D(
                200, 120, first.bands(), List.of()));

        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D(1, 120, first.bands()));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D(200, 8_193, first.bands()));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D(200, 120, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D(200, 120, List.of(
                        first.bands().get(1), first.bands().get(0))));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D.Band(
                        1, 2, 0, 1, 2, 3));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D.Band(
                        Double.NaN, 2, 3, 1, 2, 3));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D.Column(12,
                        List.of(1.0, 2.0, 3.0),
                        List.of(1.0, 2.0, 3.0)));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D.Column(12,
                        List.of(1.0, 2.0, 2.0, 4.0),
                        List.of(1.0, 2.0, 3.0, 4.0)));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D.Column(12,
                        List.of(1.0, 2.0, 3.0, 4.0),
                        List.of(1.0, 3.0, 2.0, 4.0)));
        assertThrows(IllegalArgumentException.class,
                () -> new StackedPieceTransform2D(200, 120, first.bands(),
                        List.of(new StackedPieceTransform2D.Column(20,
                                        List.of(1.0, 2.0, 3.0, 4.0),
                                        List.of(1.0, 2.0, 3.0, 4.0)),
                                new StackedPieceTransform2D.Column(20,
                                        List.of(2.0, 3.0, 4.0, 5.0),
                                        List.of(2.0, 3.0, 4.0, 5.0)))));
    }

    private static StackedPieceTransform2D rowTransform() {
        return new StackedPieceTransform2D(200, 120, List.of(
                new StackedPieceTransform2D.Band(
                        10, 80, 60, 8, 78, 70),
                new StackedPieceTransform2D.Band(
                        50, 95, 80, 52, 110, 90),
                new StackedPieceTransform2D.Band(
                        90, 85, 70, 100, 100, 75)));
    }

    private static Point2D p(final double x, final double y) {
        return new Point2D(x, y);
    }

    private static void assertPoint(
            final Point2D expected,
            final Point2D actual,
            final double tolerance) {
        assertEquals(expected.x(), actual.x(), tolerance);
        assertEquals(expected.y(), actual.y(), tolerance);
    }

    private static double distanceToPolyline(
            final Point2D point, final List<Point2D> path) {
        double minimum = Double.POSITIVE_INFINITY;
        for (int index = 0; index < path.size() - 1; index++) {
            final Point2D start = path.get(index);
            final Point2D end = path.get(index + 1);
            final double dx = end.x() - start.x();
            final double dy = end.y() - start.y();
            final double lengthSquared = dx * dx + dy * dy;
            final double projection = lengthSquared == 0.0 ? 0.0
                    : Math.max(0.0, Math.min(1.0,
                            ((point.x() - start.x()) * dx
                                    + (point.y() - start.y()) * dy)
                                    / lengthSquared));
            final double distance = Math.hypot(
                    point.x() - (start.x() + projection * dx),
                    point.y() - (start.y() + projection * dy));
            minimum = Math.min(minimum, distance);
        }
        return minimum;
    }
}
