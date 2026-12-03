package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.junit.jupiter.api.Test;

class AnalysisViewportTest {
    @Test void zoomKeepsTheSourcePointUnderThePointerAndPanOnlyChangesDisplay() {
        var v = new AnalysisViewport(); v.bounds(new Bounds(97, 211, 3500, 2700)); v.size(817, 541);
        double x = v.sourceX(401), y = v.sourceY(287);
        for (int i = 0; i < 12; i++) v.zoom(1.25, 401, 287);
        assertEquals(x, v.sourceX(401), 1e-10); assertEquals(y, v.sourceY(287), 1e-10);
        v.pan(37, -29);
        assertEquals(x, v.sourceX(438), 1e-10); assertEquals(y, v.sourceY(258), 1e-10);
        for (double sx : new double[]{97, 188.25, 2499.75}) {
            assertEquals(sx, v.sourceX(v.screenX(sx)), 1e-9);
        }
        v.fit(); assertEquals(v.area().getCenterX(), v.screenX(97 + 1750 - .5), 1e-9);
        assertEquals(v.area().getCenterY(), v.screenY(211 + 1350 - .5), 1e-9);
    }
    @Test void visiblePixelsRemainInsideSourceAtEveryZoomAndResize() {
        var full = new Bounds(10, 30, 401, 293); var v = new AnalysisViewport(); v.bounds(full);
        for (int size : new int[]{1, 300, 1800}) {
            v.size(size, size / 2);
            for (double factor : new double[]{.01, 5, 1000, .25}) {
                v.zoom(factor, 32, 31); v.pan(1e6, -1e6); var b = v.visible();
                assertTrue(b.minimumX() >= full.minimumX()); assertTrue(b.minimumY() >= full.minimumY());
                assertTrue(b.maximumXExclusive() <= full.maximumXExclusive()); assertTrue(b.maximumYExclusive() <= full.maximumYExclusive());
                assertTrue(Double.isFinite(v.scale()) && v.scale() > 0);
            }
        }
    }
    @Test void headerAndLetterboxAreNotImageCoordinates() {
        var v = new AnalysisViewport(); v.bounds(new Bounds(0, 0, 80, 20)); v.size(800, 600);
        assertFalse(v.contains(20, 10)); assertFalse(v.contains(20, 580)); assertTrue(v.contains(20, v.area().getCenterY()));
    }
    @Test void zoomInLetterboxAndWindowResizeCannotHideTheImage() {
        var v = new AnalysisViewport(); v.bounds(new Bounds(10, 30, 20, 1000)); v.size(600, 400);
        v.zoom(1.2, 580, 200);
        assertImageIntersectsViewport(v);
        assertEquals(v.area().getCenterX(), v.screenX(19.5), 1e-9, "Letterbox zoom stays centred on the visible image");
        v.pan(500, 300); v.size(100, 90); assertImageIntersectsViewport(v);
        v.zoom(.25, -1000, -1000); assertImageIntersectsViewport(v);
    }
    private static void assertImageIntersectsViewport(AnalysisViewport v) {
        var image = new java.awt.geom.Rectangle2D.Double(v.screenX(9.5), v.screenY(29.5), 20 * v.scale(), 1000 * v.scale());
        assertTrue(image.intersects(v.area()), "The source must remain reachable after zoom or resize");
    }
}
