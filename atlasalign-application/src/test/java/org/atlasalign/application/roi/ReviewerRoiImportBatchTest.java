package org.atlasalign.application.roi;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.atlasalign.application.roi.ReviewerRoiSession.CompletedImport;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ReviewerRoiImportBatchTest {
    @Test void severalImportsCommitAsOneUndoWithExactMasksAndRetainUnfinishedWork() {
        var session = new ReviewerRoiSession("S40",50,40);
        session.newPolygon("Unfinished",ReviewerRoiSide.UNKNOWN,RoiPartOperation.ADD);
        session.addVertex(new Point2D(3.25,4.75));
        var before = session.snapshot();
        var ids = session.importCompletedBatch(List.of(request("DG",8),request("DG",22)));
        var after = session.snapshot();
        assertEquals(3,after.rois().size());
        assertEquals(before.rois().get(0),after.rois().get(0));
        assertEquals(List.of("DG","DG 2"),after.rois().subList(1,3).stream().map(ReviewerRoi::name).toList());
        assertEquals(ids,after.rois().subList(1,3).stream().map(ReviewerRoi::id).toList());
        var masks = after.rois().subList(1,3).stream()
                .map(roi -> ManualRoiFootprint.rasterize(roi,50,40).maskBytes()).toList();
        session.undo();
        assertEquals(before.rois(),session.snapshot().rois());
        assertEquals(before.activePartId(),session.snapshot().activePartId());
        session.redo();
        assertEquals(after.rois(),session.snapshot().rois());
        for(int i=0;i<2;i++) assertArrayEquals(masks.get(i),
                ManualRoiFootprint.rasterize(session.snapshot().rois().get(i+1),50,40).maskBytes());
    }

    @Test void invalidLaterItemChangesNeitherGeometryHistoryNorFutureIdentifiers() {
        var session = new ReviewerRoiSession("S40",50,40);
        var control = new ReviewerRoiSession("S40",50,40);
        var before = session.snapshot();
        assertThrows(IllegalArgumentException.class,
                () -> session.importCompletedBatch(List.of(request("Valid",8),request("Outside",48))));
        assertEquals(before,session.snapshot());
        assertFalse(session.canUndo());
        assertFalse(session.canRedo());
        assertEquals(control.importCompletedBatch(List.of(request("Valid",8))),
                session.importCompletedBatch(List.of(request("Valid",8))));
        assertEquals(control.snapshot(),session.snapshot());
    }

    private static CompletedImport request(String name,double x) {
        return new CompletedImport(name,ReviewerRoiSide.BILATERAL,List.of(
                new ReviewerRoiPart("source-part",RoiPartOperation.ADD,List.of(
                        new ReviewerRoiVertex("a",new Point2D(x,4.25)),
                        new ReviewerRoiVertex("b",new Point2D(x+8.5,4.25)),
                        new ReviewerRoiVertex("c",new Point2D(x+8.5,15.75)),
                        new ReviewerRoiVertex("d",new Point2D(x,15.75))),true)));
    }
}
