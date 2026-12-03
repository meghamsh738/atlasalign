package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.IntPredicate;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualRoiEditorPanelTest {

    @Test
    void sideSelectedAtlasMaskIncludesItsHoleAndEveryDisconnectedPiece() {
        final int width = 12;
        final int height = 9;
        final int[] labels = new int[width * height];
        fill(labels, width, 1, 1, 5, 5, 1);
        fill(labels, width, 2, 2, 4, 4, 0);
        fill(labels, width, 9, 2, 10, 3, 1);

        final List<List<Point2D>> rings = ManualRoiEditorPanel
                .selectedRegionLoops(labels, width, height, value -> value == 1,
                        ReviewerRoiSide.BILATERAL);

        assertEquals(3, rings.size());
        assertTrue(signedArea(rings.get(0)) > 0.0,
                "the first ring is the largest exterior boundary");
        assertTrue(signedArea(rings.get(1)) > 0.0,
                "the second positive ring is the disconnected atlas piece");
        assertTrue(signedArea(rings.get(2)) < 0.0,
                "the annotation hole is returned with opposite winding");
    }

    @Test
    void sideSelectionCanReportNoOutlineOnChosenSide() {
        final int width = 7;
        final int height = 3;
        final int[] labels = new int[width * height];
        fill(labels, width, 5, 1, 5, 1, 1);
        final IntPredicate selectedLabel = value -> value == 1;

        assertTrue(ManualRoiEditorPanel.selectedRegionLoops(labels, width,
                height, selectedLabel, ReviewerRoiSide.LEFT).isEmpty());
        assertEquals(1, ManualRoiEditorPanel.selectedRegionLoops(labels, width,
                height, selectedLabel, ReviewerRoiSide.RIGHT).size());
    }

    @Test
    void offFrameTemplateMovesAsOneShapeWithoutChangingHoleGeometry() {
        final List<List<Point2D>> loops = List.of(
                loop(-30, -30, -10, -30, -10, -10, -30, -10),
                loop(-25, -25, -15, -25, -15, -15, -25, -15));

        final List<List<Point2D>> fitted = ManualRoiEditorPanel
                .fitLoopsToSource(loops, 30, 30);

        assertEquals(loops.size(), fitted.size());
        assertTrue(fitted.stream().flatMap(List::stream).allMatch(point ->
                point.x() >= 0.0 && point.x() <= 29.0
                        && point.y() >= 0.0 && point.y() <= 29.0));
        final double dx = fitted.get(0).get(0).x() - loops.get(0).get(0).x();
        final double dy = fitted.get(0).get(0).y() - loops.get(0).get(0).y();
        for (int ring = 0; ring < loops.size(); ring++) {
            for (int vertex = 0; vertex < loops.get(ring).size(); vertex++) {
                final Point2D original = loops.get(ring).get(vertex);
                final Point2D moved = fitted.get(ring).get(vertex);
                assertEquals(original.x() + dx, moved.x(), 1e-8);
                assertEquals(original.y() + dy, moved.y(), 1e-8);
            }
        }
        assertFalse(fitted.get(0).equals(loops.get(0)),
                "the template is translated into view as a whole");
    }

    private static double signedArea(final List<Point2D> loop) {
        double result = 0.0;
        for (int index = 0; index < loop.size(); index++) {
            final Point2D first = loop.get(index);
            final Point2D second = loop.get((index + 1) % loop.size());
            result += first.x() * second.y() - second.x() * first.y();
        }
        return result * 0.5;
    }

    private static void fill(final int[] labels, final int width,
            final int firstX, final int firstY,
            final int lastX, final int lastY, final int label) {
        for (int y = firstY; y <= lastY; y++) {
            for (int x = firstX; x <= lastX; x++) {
                labels[y * width + x] = label;
            }
        }
    }

    private static List<Point2D> loop(final double... coordinates) {
        final java.util.ArrayList<Point2D> result = new java.util.ArrayList<>();
        for (int index = 0; index < coordinates.length; index += 2) {
            result.add(new Point2D(coordinates[index], coordinates[index + 1]));
        }
        return List.copyOf(result);
    }
}
