package org.atlasalign.application.roi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ReviewerRoiSessionTest {

    @Test
    void copiedEvenOddGuideKeepsDonutHoleAndSeparatePieceInTheExactMask() {
        final var session = new ReviewerRoiSession("S1", 50, 40);
        final String id = session.createFromGuideEvenOdd("DG",
                ReviewerRoiSide.LEFT, guide(), List.of(
                        loop(1, 1, 21, 1, 21, 21, 1, 21),
                        loop(6, 6, 16, 6, 16, 16, 6, 16),
                        loop(30, 1, 38, 1, 38, 9, 30, 9)));
        final ReviewerRoi roi = session.snapshot().activeRoi().orElseThrow();
        final ManualRoiFootprint footprint = ManualRoiFootprint.rasterize(
                roi, 50, 40);

        assertEquals(id, roi.id());
        assertEquals(2, roi.parts().stream().filter(part ->
                part.operation() == RoiPartOperation.ADD).count());
        assertEquals(1, roi.parts().stream().filter(part ->
                part.operation() == RoiPartOperation.SUBTRACT).count());
        assertTrue(footprint.containsSourcePixel(3, 3));
        assertFalse(footprint.containsSourcePixel(10, 10),
                "the annotation hole must not become export pixels");
        assertTrue(footprint.containsSourcePixel(32, 3),
                "the disconnected annotation piece must be retained");

        session.undo();
        assertTrue(session.snapshot().rois().isEmpty());
    }

    @Test
    void guideWithIslandInsideHoleKeepsAllThreeFilledAndEmptyZones() {
        final var session = new ReviewerRoiSession("S1", 40, 40);
        final var before = session.snapshot();
        final String id = session.createFromGuideEvenOdd("Island",
                ReviewerRoiSide.LEFT, guide(), List.of(
                        loop(0.5, 0.5, 30.5, 0.5, 30.5, 30.5, 0.5, 30.5),
                        loop(5.5, 5.5, 25.5, 5.5, 25.5, 25.5, 5.5, 25.5),
                        loop(10.5, 10.5, 20.5, 10.5, 20.5, 20.5, 10.5, 20.5)));

        final var after = session.snapshot();
        final ReviewerRoi island = after.activeRoi().orElseThrow();
        assertTrue(after.revision() > before.revision());
        assertTrue(ManualRoiFootprint.containsSourcePixel(
                island, 2, 2, 40, 40), "outer tissue stays filled");
        assertFalse(ManualRoiFootprint.containsSourcePixel(
                island, 7, 7, 40, 40), "the surrounding hole stays empty");
        assertTrue(ManualRoiFootprint.containsSourcePixel(
                island, 12, 12, 40, 40), "the nested tissue island stays filled");
        assertTrue(island.parts().stream().anyMatch(part ->
                part.operation() == RoiPartOperation.ADD));
        assertTrue(island.parts().stream().anyMatch(part ->
                part.operation() == RoiPartOperation.SUBTRACT));
        assertEquals(id, island.id());
        for (int y = 0; y < 40; y++) {
            for (int x = 0; x < 40; x++) {
                final boolean inOuter = x > 0.5 && x < 30.5
                        && y > 0.5 && y < 30.5;
                final boolean inHole = x > 5.5 && x < 25.5
                        && y > 5.5 && y < 25.5;
                final boolean inIsland = x > 10.5 && x < 20.5
                        && y > 10.5 && y < 20.5;
                assertEquals(inOuter && (!inHole || inIsland),
                        ManualRoiFootprint.containsSourcePixel(
                                island, x, y, 40, 40),
                        "exact even-odd mask at source pixel " + x + "," + y);
            }
        }
    }

    @Test
    void uniformTransformKeepsHoleAndUsesOneUndoableBoundsCentreEdit() {
        final var session = new ReviewerRoiSession("S1", 60, 60);
        final String id = session.createFromGuideEvenOdd("DG",
                ReviewerRoiSide.LEFT, guide(), List.of(
                        loop(10, 10, 30, 10, 30, 20, 10, 20),
                        loop(15, 12, 20, 12, 20, 18, 15, 18)));
        final var before = session.snapshot();
        final long previousRevision = before.revision();

        session.transformUniform(id, Math.PI / 2.0, 1.0);

        final var after = session.snapshot();
        final ReviewerRoi transformed = after.activeRoi().orElseThrow();
        assertEquals(previousRevision + 1, after.revision());
        final var outer = transformed.parts().stream()
                .filter(part -> part.operation() == RoiPartOperation.ADD)
                .max(java.util.Comparator.comparingDouble(part ->
                        part.vertices().stream().mapToDouble(vertex ->
                                vertex.sourcePoint().x()).max().orElseThrow()
                        - part.vertices().stream().mapToDouble(vertex ->
                                vertex.sourcePoint().x()).min().orElseThrow()))
                .orElseThrow();
        final double minimumX = outer.vertices().stream()
                .mapToDouble(vertex -> vertex.sourcePoint().x())
                .min().orElseThrow();
        final double maximumX = outer.vertices().stream()
                .mapToDouble(vertex -> vertex.sourcePoint().x())
                .max().orElseThrow();
        final double minimumY = outer.vertices().stream()
                .mapToDouble(vertex -> vertex.sourcePoint().y())
                .min().orElseThrow();
        final double maximumY = outer.vertices().stream()
                .mapToDouble(vertex -> vertex.sourcePoint().y())
                .max().orElseThrow();
        assertEquals(15.0, minimumX, 1e-8);
        assertEquals(25.0, maximumX, 1e-8);
        assertEquals(5.0, minimumY, 1e-8);
        assertEquals(25.0, maximumY, 1e-8);
        assertEquals(1, transformed.parts().stream().filter(part ->
                part.operation() == RoiPartOperation.SUBTRACT).count());
        assertFalse(ManualRoiFootprint.containsSourcePixel(
                transformed, 20, 13, 60, 60),
                "the transformed hole must still be outside the export mask");
        assertTrue(ManualRoiFootprint.containsSourcePixel(
                transformed, 23, 7, 60, 60));

        session.undo();
        assertEquals(before.activeRoi(), session.snapshot().activeRoi());
    }

    @Test
    void largeUniformTransformFitsWholeShapeIntoSourceInsteadOfClippingVertices() {
        final var session = new ReviewerRoiSession("S1", 40, 35);
        final String id = session.createFromGuideEvenOdd("DG",
                ReviewerRoiSide.LEFT, guide(), List.of(
                        loop(2, 2, 20, 2, 20, 14, 2, 14),
                        loop(6, 5, 11, 5, 11, 10, 6, 10)));

        session.transformUniform(id, Math.toRadians(35.0), 3.0);

        final ReviewerRoi transformed = session.snapshot().activeRoi()
                .orElseThrow();
        assertTrue(transformed.parts().stream().flatMap(part ->
                part.vertices().stream()).map(vertex ->
                        vertex.sourcePoint()).allMatch(point ->
                                point.x() >= 0.0 && point.x() <= 39.0
                                        && point.y() >= 0.0
                                        && point.y() <= 34.0));
        assertEquals(1, transformed.parts().stream().filter(part ->
                part.operation() == RoiPartOperation.SUBTRACT).count());
        assertFalse(ManualRoiFootprint.containsSourcePixel(
                transformed, 17, 14, 40, 35));
    }

    private static ReviewerRoiGuideLink guide() {
        return new ReviewerRoiGuideLink(10, "DG", "Dentate gyrus", true,
                "atlas-test", 100, 0);
    }

    private static List<Point2D> loop(final double... coordinates) {
        final java.util.ArrayList<Point2D> points = new java.util.ArrayList<>();
        for (int index = 0; index < coordinates.length; index += 2) {
            points.add(new Point2D(coordinates[index], coordinates[index + 1]));
        }
        return List.copyOf(points);
    }

    @Test
    void selectedVerticesMoveTogetherWithOneUndoAndRejectPartialOutOfBoundsMoves() {
        var session = new ReviewerRoiSession("S1", 100, 80);
        String id = session.newPolygon("DG", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        for (var p : java.util.List.of(new Point2D(10, 10), new Point2D(30, 10),
                new Point2D(30, 30), new Point2D(10, 30))) session.addVertex(p);
        session.finishActivePart();
        var before = session.snapshot().activeRoi().orElseThrow();
        var vertices = before.parts().get(0).vertices();
        var selected = java.util.Set.of(vertices.get(0).id(), vertices.get(1).id());
        session.translateVertices(id, selected, 5, 3);
        var after = session.snapshot().activeRoi().orElseThrow();
        assertEquals(new Point2D(15, 13), after.parts().get(0).vertices().get(0).sourcePoint());
        assertEquals(new Point2D(35, 13), after.parts().get(0).vertices().get(1).sourcePoint());
        assertEquals(vertices.get(2), after.parts().get(0).vertices().get(2));
        session.undo(); assertEquals(before, session.snapshot().activeRoi().orElseThrow());
        session.redo(); assertEquals(after, session.snapshot().activeRoi().orElseThrow());
        var snapshot = session.snapshot();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> session.translateVertices(id, selected, 80, 0));
        assertEquals(snapshot, session.snapshot(), "no selected point may move if any point is outside the source");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> session.translateVertices(id, java.util.Set.of(vertices.get(0).id(), "missing"), 1, 0));
        assertEquals(snapshot, session.snapshot());
    }

    @Test
    void deletingMultipleRoisIsAtomicAndUndoRestoresExactOrderAndGeometry() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        final String a = session.newPolygon("A", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        session.addVertex(new Point2D(1, 1));
        session.addVertex(new Point2D(10, 1));
        session.addVertex(new Point2D(1, 10));
        session.finishActivePart();
        final String b = session.duplicate(a);
        final String c = session.duplicate(a);
        final var before = session.snapshot();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> session.deleteAll(java.util.List.of(a, "missing")));
        assertEquals(before, session.snapshot());
        session.deleteAll(java.util.List.of(a, c));
        assertEquals(java.util.List.of(b), session.snapshot().rois().stream().map(ReviewerRoi::id).toList());
        session.undo();
        assertEquals(before.rois(), session.snapshot().rois());
        session.redo();
        assertEquals(java.util.List.of(b), session.snapshot().rois().stream().map(ReviewerRoi::id).toList());
    }

    @Test
    void editsNamedSourceCoordinateRoisWithIndependentLocalHistory() {
        final ReviewerRoiSession session = new ReviewerRoiSession(
                "Section 1", 100, 80);
        final String id = session.newPolygon(
                "DG left", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        session.addVertex(new Point2D(10, 10));
        session.addVertex(new Point2D(30, 10));
        session.addVertex(new Point2D(30, 30));
        session.addVertex(new Point2D(10, 30));
        session.finishActivePart();
        final String vertexId = session.snapshot().activeRoi()
                .orElseThrow().parts().get(0).vertices().get(0).id();

        session.moveVertex(id,
                session.snapshot().activeRoi().orElseThrow()
                        .parts().get(0).id(),
                vertexId, new Point2D(5, 7));
        assertEquals(new Point2D(5, 7), session.snapshot().activeRoi()
                .orElseThrow().parts().get(0).vertices().get(0)
                .sourcePoint());
        assertEquals(1, session.snapshot().exportableRois().size());

        session.undo();
        assertEquals(new Point2D(10, 10), session.snapshot().activeRoi()
                .orElseThrow().parts().get(0).vertices().get(0)
                .sourcePoint());
        session.redo();
        assertEquals(new Point2D(5, 7), session.snapshot().activeRoi()
                .orElseThrow().parts().get(0).vertices().get(0)
                .sourcePoint());

        session.setSelectedForExport(id, false);
        assertTrue(session.snapshot().exportableRois().isEmpty());
        session.setSelectedForExport(id, true);
        assertFalse(session.snapshot().exportableRois().isEmpty());
    }

    @Test
    void cancellingAnUnfinishedPartPreservesFinishedGeometry() {
        final ReviewerRoiSession session = new ReviewerRoiSession(
                "S1", 50, 50);
        session.newPolygon("ROI", ReviewerRoiSide.UNKNOWN,
                RoiPartOperation.ADD);
        session.addVertex(new Point2D(2, 2));
        session.addVertex(new Point2D(20, 2));
        session.addVertex(new Point2D(10, 20));
        session.finishActivePart();
        session.addPart(RoiPartOperation.SUBTRACT);
        session.addVertex(new Point2D(5, 5));

        session.cancelDraft();

        assertTrue(session.snapshot().activeRoi().orElseThrow().finished());
        assertEquals(1,
                session.snapshot().activeRoi().orElseThrow().parts().size());
    }
}
