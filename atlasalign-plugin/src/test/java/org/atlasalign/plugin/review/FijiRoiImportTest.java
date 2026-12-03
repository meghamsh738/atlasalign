package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;

import ij.gui.Line;
import ij.gui.OvalRoi;
import ij.gui.PointRoi;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.gui.ShapeRoi;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.atlasalign.application.roi.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class FijiRoiImportTest {
    @Test void noExplicitSelectionNeverWidensToAllManagerRois() {
        final Roi[] all = {new Roi(2,2,5,5), new Roi(8,8,6,6)};
        assertEquals(0,FijiRoiImport.selectedOnly(all,new int[0]).length);
        assertArrayEquals(new Roi[]{all[1]},FijiRoiImport.selectedOnly(all,new int[]{1}));
        assertThrows(IllegalArgumentException.class,
                () -> FijiRoiImport.selectedOnly(all,new int[]{2}));
    }

    @Test void supportedPolygonsKeepSubpixelVerticesAndEveryFijiMaskPixel() {
        for (float offset : new float[]{0, .25f, .75f}) {
            var polygon = new PolygonRoi(new float[]{2+offset, 8+offset, 2+offset},
                    new float[]{2+offset, 2+offset, 8+offset}, 3, Roi.POLYGON);
            polygon.setName("DG imported");
            var prepared = FijiRoiImport.prepare(new Roi[]{polygon}, 40, 35,
                    ReviewerRoiSide.LEFT, () -> false, ignored -> {});
            assertEquals(new Point2D(1.5+offset, 1.5+offset),
                    prepared.get(0).parts().get(0).vertices().get(0).sourcePoint());
            var session = new ReviewerRoiSession("section", 40, 35);
            session.importCompletedBatch(prepared);
            var mask = ManualRoiFootprint.rasterize(session.snapshot().rois().get(0), 40, 35);
            for (int y=0;y<35;y++) for (int x=0;x<40;x++)
                assertEquals(polygon.contains(x,y), mask.containsSourcePixel(x,y), "pixel "+x+","+y);
        }
    }

    @Test void rectanglesUseExplicitCellEdgeToPixelCentreConversion() {
        Roi source = new Roi(3, 5, 9, 7);
        var prepared = FijiRoiImport.prepare(new Roi[]{source}, 30, 25,
                ReviewerRoiSide.UNKNOWN, () -> false, ignored -> {});
        var points = prepared.get(0).parts().get(0).vertices().stream()
                .map(ReviewerRoiVertex::sourcePoint).toList();
        assertEquals(List.of(new Point2D(2.5,4.5),new Point2D(11.5,4.5),
                new Point2D(11.5,11.5),new Point2D(2.5,11.5)), points);
    }

    @Test void unsupportedOrDifferentMasksAreRefusedWithoutClampingOrFlattening() {
        var compound = new ShapeRoi(new Roi(3,3,18,18));
        compound.not(new ShapeRoi(new Roi(8,8,3,3)));
        var spline = new PolygonRoi(new int[]{4,19,18,8},new int[]{4,6,20,17},4,Roi.POLYGON);
        spline.fitSpline();
        for (Roi source : List.of(compound, new OvalRoi(4,4,9,9), new Line(3,3,9,9),
                new PointRoi(5,5), spline, new Roi(0,0,12,12))) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> FijiRoiImport.prepare(new Roi[]{new Roi(2,2,5,5), source},30,30,
                            ReviewerRoiSide.LEFT, () -> false, ignored -> {}));
            assertTrue(failure.getMessage().contains("No ROIs were imported"));
        }
        // A Fiji boundary exactly on a pixel-centre tie has different inclusion rules.
        // Refuse it, rather than changing a point by an epsilon to make it pass.
        var tied = new PolygonRoi(new float[]{2.5f,8.5f,2.5f},
                new float[]{2.5f,2.5f,8.5f},3,Roi.POLYGON);
        assertThrows(IllegalArgumentException.class, () -> FijiRoiImport.prepare(
                new Roi[]{tied},30,30,ReviewerRoiSide.LEFT, () -> false, ignored -> {}));
    }

    @Test void cancellationNeverReturnsAPartialImport() {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        assertThrows(CancellationException.class, () -> FijiRoiImport.prepare(
                new Roi[]{new Roi(3,3,9,9),new Roi(5,5,9,9)},30,30,
                ReviewerRoiSide.RIGHT,cancelled::get, progress -> cancelled.set(true)));
    }
}
