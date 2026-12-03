package org.atlasalign.application.roi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ReviewerRoiTrimTest {

    @Test
    void removingOneFinalUnionComponentIncludesOverlappingAddsAndItsHole() {
        final ReviewerRoiSession session = new ReviewerRoiSession(
                "S1", 100, 80);
        final String id = addRectangle(session, null,
                RoiPartOperation.ADD, 5, 5, 30, 30);
        addRectangle(session, id, RoiPartOperation.ADD, 20, 5, 45, 30);
        addRectangle(session, id, RoiPartOperation.SUBTRACT, 25, 10, 35, 20);
        addRectangle(session, id, RoiPartOperation.ADD, 60, 10, 80, 30);
        final ReviewerRoi before = session.snapshot().activeRoi()
                .orElseThrow();
        final long beforeRevision = session.snapshot().revision();
        final var beforeMask = ManualRoiFootprint.rasterize(before, 100, 80);

        final ReviewerRoiSession.TrimPreview preview =
                session.previewRemovePieceAt(new Point2D(10, 10));

        assertEquals(ReviewerRoiSession.TrimStatus.READY, preview.status());
        assertEquals(1, preview.affectedComponents().size());
        assertEquals(2, preview.affectedComponents().get(0).size(),
                "the overlap forms one connected piece and its hole remains part of the target");
        assertEquals(RoiPartOperation.SUBTRACT,
                preview.affectedComponents().get(0).get(1).operation());

        session.applyTrim(preview);

        final ReviewerRoi after = session.snapshot().activeRoi()
                .orElseThrow();
        assertEquals(beforeRevision + 1, session.snapshot().revision(),
                "a trim is one atomic ROI edit");
        assertEquals(1, after.parts().size());
        assertEquals(RoiPartOperation.ADD, after.parts().get(0).operation());
        assertTrue(ManualRoiFootprint.containsSourcePixel(after,
                65, 15, 100, 80));
        assertFalse(ManualRoiFootprint.containsSourcePixel(after,
                10, 10, 100, 80));
        assertMaskEqualsExpected(beforeMask, after, 100, 80,
                (x, y) -> x >= 5 && x <= 45 && y >= 5 && y <= 30);

        session.undo();
        assertEquals(before, session.snapshot().activeRoi().orElseThrow(),
                "one ROI Undo restores the exact original parts and vertex IDs");
        session.redo();
        assertEquals(after, session.snapshot().activeRoi().orElseThrow());
    }

    @Test
    void interiorCutLeavesAHoleAndPreservesEveryOtherExportPixel() {
        final ReviewerRoiSession session = rectangleSession(
                10, 10, 70, 70);
        final ReviewerRoi before = session.snapshot().activeRoi()
                .orElseThrow();
        final var beforeMask = ManualRoiFootprint.rasterize(before, 100, 80);
        final long beforeRevision = session.snapshot().revision();

        final var preview = session.previewCut(List.of(
                new Point2D(30, 30), new Point2D(50, 30),
                new Point2D(50, 50), new Point2D(30, 50)));

        assertEquals(ReviewerRoiSession.TrimStatus.READY, preview.status());
        assertEquals(2, preview.remainingContours().size(),
                "the replacement uses one ADD contour and one SUBTRACT contour");
        assertEquals(RoiPartOperation.ADD,
                preview.remainingContours().get(0).operation());
        assertEquals(RoiPartOperation.SUBTRACT,
                preview.remainingContours().get(1).operation());

        session.applyTrim(preview);

        final ReviewerRoi after = session.snapshot().activeRoi()
                .orElseThrow();
        assertEquals(beforeRevision + 1, session.snapshot().revision());
        assertFalse(ManualRoiFootprint.containsSourcePixel(after,
                40, 40, 100, 80));
        assertTrue(ManualRoiFootprint.containsSourcePixel(after,
                20, 20, 100, 80));
        assertMaskEqualsExpected(beforeMask, after, 100, 80,
                (x, y) -> x >= 30 && x <= 50 && y >= 30 && y <= 50);
        session.undo();
        assertEquals(before, session.snapshot().activeRoi().orElseThrow());
        session.redo();
        assertEquals(after, session.snapshot().activeRoi().orElseThrow());
    }

    @Test
    void edgeToEdgeCutSplitsAComponentWithoutChangingUncutPixels() {
        final ReviewerRoiSession session = rectangleSession(
                10, 10, 70, 70);
        final var before = session.snapshot().activeRoi().orElseThrow();
        final var beforeMask = ManualRoiFootprint.rasterize(before, 100, 80);
        final var preview = session.previewCut(List.of(
                new Point2D(35, 0), new Point2D(45, 0),
                new Point2D(45, 79), new Point2D(35, 79)));

        assertEquals(ReviewerRoiSession.TrimStatus.READY, preview.status());
        assertEquals(2, preview.remainingContours().stream()
                .filter(contour -> contour.operation() == RoiPartOperation.ADD)
                .count(), "a cut through the boundary splits the piece");
        session.applyTrim(preview);

        final var after = session.snapshot().activeRoi().orElseThrow();
        assertFalse(ManualRoiFootprint.containsSourcePixel(after,
                40, 40, 100, 80));
        assertTrue(ManualRoiFootprint.containsSourcePixel(after,
                25, 40, 100, 80));
        assertTrue(ManualRoiFootprint.containsSourcePixel(after,
                55, 40, 100, 80));
        assertMaskEqualsExpected(beforeMask, after, 100, 80,
                (x, y) -> x >= 35 && x <= 45);
    }

    @Test
    void pieceRemovalKeepsASmallDisconnectedComponent() {
        final ReviewerRoiSession session = rectangleSession(
                10, 10, 70, 70);
        final String roiId = session.snapshot().activeRoiId().orElseThrow();
        addRectangle(session, roiId, RoiPartOperation.ADD,
                80, 20, 81, 21);
        final var beforeMask = ManualRoiFootprint.rasterize(
                session.snapshot().activeRoi().orElseThrow(), 100, 80);
        final var preview = session.previewRemovePieceAt(
                new Point2D(20, 20));

        assertEquals(ReviewerRoiSession.TrimStatus.READY, preview.status(),
                "trimming does not apply a small-fragment cutoff");
        session.applyTrim(preview);
        final var after = session.snapshot().activeRoi().orElseThrow();
        final var afterMask = ManualRoiFootprint.rasterize(after, 100, 80);
        assertEquals(2, afterMask.bounds().width());
        assertEquals(2, afterMask.bounds().height());
        assertEquals(4, afterMask.pixelCount());
        assertTrue(ManualRoiFootprint.containsSourcePixel(after,
                80, 20, 100, 80));
        assertMaskEqualsExpected(beforeMask, after, 100, 80,
                (x, y) -> x >= 10 && x <= 70 && y >= 10 && y <= 70);
    }

    @Test
    void eraseEntireRoiIsOnlyPreviewedAndRequiresDeleteRoi() {
        final ReviewerRoiSession session = rectangleSession(
                10, 10, 40, 40);
        final var before = session.snapshot();
        final var preview = session.previewCut(List.of(
                new Point2D(0, 0), new Point2D(50, 0),
                new Point2D(50, 50), new Point2D(0, 50)));

        assertEquals(ReviewerRoiSession.TrimStatus.WOULD_EMPTY_ROI,
                preview.status());
        final IllegalStateException error = assertThrows(
                IllegalStateException.class, () -> session.applyTrim(preview));
        assertTrue(error.getMessage().contains("Delete ROI"));
        assertEquals(before, session.snapshot(),
                "an erase-all preview must not change geometry or history");
    }

    @Test
    void stalePreviewCannotBeAppliedAfterTheRoiChanges() {
        final ReviewerRoiSession session = rectangleSession(
                10, 10, 40, 40);
        final var preview = session.previewCut(List.of(
                new Point2D(20, 20), new Point2D(30, 20),
                new Point2D(30, 30), new Point2D(20, 30)));
        session.rename(session.snapshot().activeRoiId().orElseThrow(),
                "Renamed ROI");
        final var afterRename = session.snapshot();

        assertThrows(IllegalStateException.class,
                () -> session.applyTrim(preview));
        assertEquals(afterRename, session.snapshot());
    }

    private static ReviewerRoiSession rectangleSession(
            final double minimumX, final double minimumY,
            final double maximumX, final double maximumY) {
        final ReviewerRoiSession session = new ReviewerRoiSession(
                "S1", 100, 80);
        addRectangle(session, null, RoiPartOperation.ADD,
                minimumX, minimumY, maximumX, maximumY);
        return session;
    }

    private static String addRectangle(final ReviewerRoiSession session,
            final String roiId, final RoiPartOperation operation,
            final double minimumX, final double minimumY,
            final double maximumX, final double maximumY) {
        final String activeId;
        if (roiId == null) {
            activeId = session.newPolygon("ROI", ReviewerRoiSide.LEFT,
                    operation);
        } else {
            activeId = roiId;
            session.addPart(operation);
        }
        for (final Point2D point : List.of(
                new Point2D(minimumX, minimumY),
                new Point2D(maximumX, minimumY),
                new Point2D(maximumX, maximumY),
                new Point2D(minimumX, maximumY))) {
            session.addVertex(point);
        }
        session.finishActivePart();
        return activeId;
    }

    private static void assertMaskEqualsExpected(
            final ManualRoiFootprint before,
            final ReviewerRoi after,
            final int width,
            final int height,
            final ExpectedPixel expectedPixel) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final boolean expected = before.containsSourcePixel(x, y)
                        && !expectedPixel.contains(x, y);
                final boolean actuallyAfter = ManualRoiFootprint
                        .containsSourcePixel(after, x, y, width, height);
                assertEquals(expected, actuallyAfter,
                        "unexpected mask value at source pixel " + x + "," + y);
            }
        }
        assertTrue(before.pixelCount() > 0,
                "the pre-trim export footprint must remain available for comparison");
    }

    @FunctionalInterface
    private interface ExpectedPixel {
        boolean contains(int x, int y);
    }
}
