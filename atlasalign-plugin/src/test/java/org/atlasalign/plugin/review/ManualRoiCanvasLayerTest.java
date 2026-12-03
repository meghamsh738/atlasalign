package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;
import org.atlasalign.application.roi.ManualRoiFootprint;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;
import org.junit.jupiter.api.Test;

class ManualRoiCanvasLayerTest {
    @Test
    void rectangleSelectionAndGroupDragKeepGeometryFixedUntilRelease() {
        var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("ROI", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        for (var p : List.of(new Point2D(20, 20), new Point2D(60, 20),
                new Point2D(60, 60), new Point2D(20, 60))) session.addVertex(p);
        session.finishActivePart();
        var before = session.snapshot();
        var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true); layer.setBoxSelectionEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override public void translateVertices(String id, Set<String> ids, double dx, double dy) {
                session.translateVertices(id, ids, dx, dy);
            }
        });
        var screen = ScreenMapping.fit(100, 80, 100, 80);
        var panel = new JPanel();
        assertTrue(layer.press(mouse(panel, MouseEvent.MOUSE_PRESSED, 5, 5), screen));
        layer.drag(mouse(panel, MouseEvent.MOUSE_DRAGGED, 70, 30), screen);
        layer.release(mouse(panel, MouseEvent.MOUSE_RELEASED, 70, 30), screen);
        assertEquals(2, layer.selectedVertexIds().size());
        assertEquals(before, session.snapshot());
        assertTrue(layer.press(mouse(panel, MouseEvent.MOUSE_PRESSED, 20, 20), screen));
        layer.drag(mouse(panel, MouseEvent.MOUSE_DRAGGED, 24, 23), screen);
        assertEquals(before, session.snapshot());
        layer.release(mouse(panel, MouseEvent.MOUSE_RELEASED, 24, 23), screen);
        var points = session.snapshot().activeRoi().orElseThrow().parts().get(0).vertices();
        assertEquals(new Point2D(24, 23), points.get(0).sourcePoint());
        assertEquals(new Point2D(64, 23), points.get(1).sourcePoint());
        assertEquals(new Point2D(60, 60), points.get(2).sourcePoint());
        session.undo(); assertEquals(before.rois(), session.snapshot().rois());
    }

    @Test
    void compactGuideCopyKeepsExistingCornersInsteadOfUniformlyReplacingThem() {
        final List<Point2D> denseRectangle = List.of(
                new Point2D(10, 10), new Point2D(30, 10),
                new Point2D(50, 10), new Point2D(50, 30),
                new Point2D(50, 50), new Point2D(30, 50),
                new Point2D(10, 50), new Point2D(10, 30));

        final List<Point2D> copied = ManualRoiEditorPanel.resampleLoops(
                List.of(denseRectangle), 4).get(0);

        assertEquals(Set.of(new Point2D(10, 10), new Point2D(50, 10),
                new Point2D(50, 50), new Point2D(10, 50)),
                Set.copyOf(copied));
    }

    @Test
    void changedGuideIsDisclosedWithoutMovingOrApprovingThePolygon() {
        final var basis = ReviewPluginFixtures.basis();
        final var controller = new ReviewController(
                new org.atlasalign.application.AlignmentReviewSession(basis),
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new org.atlasalign.application.ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        final var model = new java.util.concurrent.atomic.AtomicReference<ReviewViewModel>();
        controller.attach(new ReviewView() {
            public void render(ReviewViewModel value) { model.set(value); }
            public void showError(String title, String message) { fail(message); }
            public void reviewClosed() { }
        });
        final var session = new ReviewerRoiSession("test", 100, 80);
        final var guide = new org.atlasalign.application.roi.ReviewerRoiGuideLink(
                1, "DG", "Dentate gyrus", true, basis.atlas().identitySha256(),
                model.get().coronalLevel(), model.get().reviewState().contentRevision());
        session.createFromGuide("DG", ReviewerRoiSide.LEFT, guide,
                java.util.List.of(java.util.List.of(new Point2D(10, 10),
                        new Point2D(40, 10), new Point2D(40, 30), new Point2D(10, 30))));
        final var roi = session.snapshot().activeRoi().orElseThrow();
        assertFalse(ManualRoiEditorPanel.reviewStatus(roi, model.get()).contains("Alignment changed"));
        controller.setCoronalLevel(model.get().coronalLevel() + 1);
        assertTrue(ManualRoiEditorPanel.reviewStatus(roi, model.get()).contains("Alignment changed since copy"));
        assertTrue(ManualRoiEditorPanel.reviewStatus(roi, model.get()).contains("not recorded automatically"));
        assertEquals(roi, session.snapshot().activeRoi().orElseThrow());
        assertFalse(controller.isAccepted());
    }

    @Test
    void handlesAppearOnHoverOrSelectionAndKeepLargeHitTargets() {
        final var session = new ReviewerRoiSession("test", 100, 80);
        session.newPolygon("thin ROI", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        for (final var p : java.util.List.of(new Point2D(10, 10), new Point2D(70, 10),
                new Point2D(70, 20), new Point2D(10, 20))) { session.addVertex(p); }
        session.finishActivePart();
        final var before = session.snapshot().activeRoi().orElseThrow();
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(session.snapshot(), new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override public void moveVertex(String r, String p, String v, Point2D point) {
                session.moveVertex(r, p, v, point);
            }
        });
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var image = new BufferedImage(100, 80, BufferedImage.TYPE_INT_ARGB);
        final var g = image.createGraphics();
        layer.paint(g, screen, 0, 100, 80);
        g.dispose();
        assertEquals(0, image.getRGB(6, 10) >>> 24,
                "a finished ROI is a clean outline by default, without always-on handles");
        assertNotEquals(0, image.getRGB(40, 10) >>> 24,
                "the exact polygon edge remains visible without hovering");
        assertMaskEquals(before, session.snapshot().activeRoi().orElseThrow());

        layer.updateHover(new java.awt.Point(10, 10), true);
        final var hoverImage = new BufferedImage(
                100, 80, BufferedImage.TYPE_INT_ARGB);
        final var hoverGraphics = hoverImage.createGraphics();
        layer.paint(hoverGraphics, screen, 0, 100, 80);
        hoverGraphics.dispose();
        assertNotEquals(0, hoverImage.getRGB(6, 10) >>> 24,
                "hovering near the active outline exposes its handle");
        assertMaskEquals(before, session.snapshot().activeRoi().orElseThrow());
        final var inactiveImage = new BufferedImage(
                100, 80, BufferedImage.TYPE_INT_ARGB);
        layer.setEnabled(false);
        final var inactiveGraphics = inactiveImage.createGraphics();
        layer.paint(inactiveGraphics, screen, 0, 100, 80);
        inactiveGraphics.dispose();
        assertEquals(0, inactiveImage.getRGB(6, 10) >>> 24,
                "handles must disappear outside the actual editable stage");
        assertNotEquals(0, inactiveImage.getRGB(10, 10) >>> 24,
                "the thin ROI outline remains visible outside the editing stage");
        layer.setEnabled(true);
        final var component = new JPanel();
        layer.setBoxSelectionEnabled(true);
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                10, 10), screen));
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 10, 10), screen);
        assertEquals(1, layer.selectedVertexIds().size());
        final var selectedImage = new BufferedImage(
                100, 80, BufferedImage.TYPE_INT_ARGB);
        final var selectedGraphics = selectedImage.createGraphics();
        layer.paint(selectedGraphics, screen, 0, 100, 80);
        selectedGraphics.dispose();
        assertNotEquals(0, selectedImage.getRGB(6, 10) >>> 24,
                "selected handles stay visible in Select dots mode");
        assertNotEquals(0, selectedImage.getRGB(70, 7) >>> 24,
                "Select dots shows unselected, nonhovered active-ROI handles too");
        layer.setBoxSelectionEnabled(false);
        layer.setTrimMode(ManualRoiTrimMode.CUT_RECTANGLE);
        final var trimmingImage = new BufferedImage(
                100, 80, BufferedImage.TYPE_INT_ARGB);
        final var trimmingGraphics = trimmingImage.createGraphics();
        layer.paint(trimmingGraphics, screen, 0, 100, 80);
        trimmingGraphics.dispose();
        assertNotEquals(0, trimmingImage.getRGB(6, 10) >>> 24,
                "selected handles remain clear while trimming");
        layer.setTrimMode(ManualRoiTrimMode.NONE);
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 3, 10), screen),
                "The original 10-pixel click target remains available outside the tiny dot");
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 15, 12), screen);
        assertEquals(before, session.snapshot().activeRoi().orElseThrow(),
                "A drag preview must not mutate source geometry before release");
        assertTrue(layer.cancelGesture(),
                "canceling a pending handle drag discards only its preview");
        assertEquals(before, session.snapshot().activeRoi().orElseThrow());
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 3, 10), screen));
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 15, 12), screen);
        layer.setEnabled(false);
        assertEquals(before, session.snapshot().activeRoi().orElseThrow(),
                "stage navigation discards an unfinished drag without committing it");
        layer.setEnabled(true);
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 3, 10), screen));
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 15, 12), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 15, 12), screen);
        assertEquals(new Point2D(15, 12), session.snapshot().activeRoi().orElseThrow()
                .parts().get(0).vertices().get(0).sourcePoint());
        assertNotEquals(maskSignature(before), maskSignature(
                session.snapshot().activeRoi().orElseThrow()));
        session.undo();
        assertEquals(before, session.snapshot().activeRoi().orElseThrow());
        session.redo();
        assertEquals(new Point2D(15, 12), session.snapshot().activeRoi().orElseThrow()
                .parts().get(0).vertices().get(0).sourcePoint());
        final String status = ManualRoiEditorPanel.reviewStatus(before, null);
        assertTrue(status.contains("Finished outline"));
        assertTrue(status.contains("Selected for exact polygon export"));
        assertTrue(status.contains("Anatomical review is not recorded automatically"));
    }

    @Test
    void unfinishedRoiVerticesRemainVisibleWithoutHover() {
        final var session = new ReviewerRoiSession("test", 100, 80);
        session.newPolygon("unfinished ROI", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        for (final Point2D point : List.of(new Point2D(20, 20),
                new Point2D(60, 20), new Point2D(60, 60))) {
            session.addVertex(point);
        }
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(session.snapshot(), new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        final var image = new BufferedImage(100, 80,
                BufferedImage.TYPE_INT_ARGB);
        final var graphics = image.createGraphics();
        layer.paint(graphics, ScreenMapping.fit(100, 80, 100, 80),
                0, 100, 80);
        graphics.dispose();

        assertNotEquals(0, image.getRGB(20, 17) >>> 24,
                "authored vertices on an unfinished outline remain discoverable");
    }

    @Test
    void edgeDragMovesOnlyItsTwoEndpointsAsOneUndoableEdit() {
        final var session = rectangleSession("edge", 100, 80,
                List.of(new Point2D(20, 20), new Point2D(60, 20),
                        new Point2D(60, 60), new Point2D(20, 60)));
        final var before = session.snapshot();
        final var beforeRoi = before.activeRoi().orElseThrow();
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void translateVertices(final String roiId,
                    final Set<String> ids, final double dx, final double dy) {
                session.translateVertices(roiId, ids, dx, dy);
            }
        });
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var component = new JPanel();
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                40, 20), screen), "the middle of a finished edge is draggable");
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 40, 25), screen);
        assertEquals(before, session.snapshot(),
                "edge preview leaves installed source geometry untouched");
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 40, 25), screen);

        final var moved = session.snapshot().activeRoi().orElseThrow();
        final var vertices = moved.parts().get(0).vertices();
        assertEquals(new Point2D(20, 25), vertices.get(0).sourcePoint());
        assertEquals(new Point2D(60, 25), vertices.get(1).sourcePoint());
        assertEquals(new Point2D(60, 60), vertices.get(2).sourcePoint());
        assertEquals(new Point2D(20, 60), vertices.get(3).sourcePoint());
        assertNotEquals(maskSignature(beforeRoi), maskSignature(moved));
        session.undo();
        assertEquals(before.rois(), session.snapshot().rois(),
                "one ROI Undo restores both edge endpoints together");
        session.redo();
        assertEquals(moved, session.snapshot().activeRoi().orElseThrow());
    }

    @Test
    void altDragMovesEveryAddPieceAndSubtractHoleTogetherAndUndoRestoresMask() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("compound", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(10, 10),
                new Point2D(60, 10), new Point2D(60, 60),
                new Point2D(10, 60)));
        session.addPart(RoiPartOperation.SUBTRACT);
        addAndFinishPart(session, List.of(new Point2D(25, 25),
                new Point2D(40, 25), new Point2D(40, 40),
                new Point2D(25, 40)));
        session.addPart(RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(70, 20),
                new Point2D(85, 20), new Point2D(85, 35),
                new Point2D(70, 35)));

        final var before = session.snapshot();
        final var beforeRoi = before.activeRoi().orElseThrow();
        final String beforeMask = maskSignature(beforeRoi);
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void translate(final String roiId,
                    final double dx, final double dy) {
                session.translate(roiId, dx, dy);
            }
        });
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var component = new JPanel();
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                15, 20, MouseEvent.ALT_DOWN_MASK), screen));
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 19, 24), screen);
        assertEquals(before, session.snapshot(),
                "whole-ROI translation previews without mutating geometry");
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 19, 24), screen);

        final var moved = session.snapshot().activeRoi().orElseThrow();
        assertEquals(3, moved.parts().size());
        for (int partIndex = 0; partIndex < moved.parts().size(); partIndex++) {
            final var oldPart = beforeRoi.parts().get(partIndex);
            final var newPart = moved.parts().get(partIndex);
            assertEquals(oldPart.operation(), newPart.operation());
            for (int vertexIndex = 0; vertexIndex < oldPart.vertices().size(); vertexIndex++) {
                final var oldPoint = oldPart.vertices().get(vertexIndex).sourcePoint();
                assertEquals(new Point2D(oldPoint.x() + 4, oldPoint.y() + 4),
                        newPart.vertices().get(vertexIndex).sourcePoint());
            }
        }
        assertFalse(ManualRoiFootprint.containsSourcePixel(moved,
                34, 34, 100, 80), "the SUBTRACT hole moves with the ROI");
        assertTrue(ManualRoiFootprint.containsSourcePixel(moved,
                75, 25, 100, 80), "the independent ADD piece moves with the ROI");
        assertNotEquals(beforeMask, maskSignature(moved));
        session.undo();
        assertEquals(before.rois(), session.snapshot().rois(),
                "one ROI Undo restores every ADD and SUBTRACT part");
        assertEquals(beforeMask, maskSignature(
                session.snapshot().activeRoi().orElseThrow()));

        final var restored = session.snapshot().activeRoi().orElseThrow();
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                45, 50), screen),
                "ordinary dragging inside the ROI body remains available");
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 47, 53), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 47, 53), screen);
        final var bodyMoved = session.snapshot().activeRoi().orElseThrow();
        assertEquals(new Point2D(12, 13), bodyMoved.parts().get(0)
                .vertices().get(0).sourcePoint());
        assertEquals(new Point2D(27, 28), bodyMoved.parts().get(1)
                .vertices().get(0).sourcePoint());
        assertEquals(new Point2D(72, 23), bodyMoved.parts().get(2)
                .vertices().get(0).sourcePoint());
        session.undo();
        assertEquals(restored, session.snapshot().activeRoi().orElseThrow());
    }

    @Test
    void subtractionOutlinesAreSolidAndPaintingDoesNotChangeTheMask() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("donut", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(10, 10),
                new Point2D(70, 10), new Point2D(70, 70),
                new Point2D(10, 70)));
        session.addPart(RoiPartOperation.SUBTRACT);
        addAndFinishPart(session, List.of(new Point2D(30, 30),
                new Point2D(50, 30), new Point2D(50, 50),
                new Point2D(30, 50)));
        final var before = session.snapshot().activeRoi().orElseThrow();
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(session.snapshot(), new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        final var image = new BufferedImage(100, 80,
                BufferedImage.TYPE_INT_ARGB);
        final var graphics = image.createGraphics();
        layer.paint(graphics, ScreenMapping.fit(100, 80, 100, 80),
                0, 100, 80);
        graphics.dispose();

        for (int x = 31; x < 50; x++) {
            assertNotEquals(0, image.getRGB(x, 30) >>> 24,
                    "the subtraction edge has no dashed gaps");
        }
        assertEquals(before, session.snapshot().activeRoi().orElseThrow());
        assertMaskEquals(before, session.snapshot().activeRoi().orElseThrow());
    }

    @Test
    void clickingThroughASubtractionHoleDoesNotSelectUnderlyingRoi() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("underlying", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(32, 32),
                new Point2D(48, 32), new Point2D(48, 48),
                new Point2D(32, 48)));
        final String underlyingId = session.snapshot().activeRoiId().orElseThrow();
        session.newPolygon("donut", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(20, 20),
                new Point2D(60, 20), new Point2D(60, 60),
                new Point2D(20, 60)));
        session.addPart(RoiPartOperation.SUBTRACT);
        addAndFinishPart(session, List.of(new Point2D(30, 30),
                new Point2D(50, 30), new Point2D(50, 50),
                new Point2D(30, 50)));
        final String donutId = session.snapshot().activeRoiId().orElseThrow();
        final var before = session.snapshot();
        final String beforeMask = maskSignature(before.activeRoi().orElseThrow());
        final var translated = new AtomicReference<>(false);
        final var selected = new AtomicReference<>(false);
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override public void select(final String roiId) {
                selected.set(true);
                session.select(roiId);
            }
            @Override public void translate(final String roiId,
                    final double dx, final double dy) {
                translated.set(true);
                session.translate(roiId, dx, dy);
            }
        });

        final var component = new JPanel();
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                40, 40), screen));
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 40, 40), screen);
        assertEquals(donutId, session.snapshot().activeRoiId().orElseThrow());
        assertNotEquals(underlyingId, session.snapshot().activeRoiId().orElseThrow());
        assertFalse(selected.get(), "a hole click must not activate the ROI underneath");
        assertFalse(translated.get(), "a hole click must not move the ROI underneath");
        assertEquals(before.rois(), session.snapshot().rois());
        assertEquals(beforeMask, maskSignature(
                session.snapshot().activeRoi().orElseThrow()));
    }

    @Test
    void laterAddDoesNotRefillSubtractionHoleInCanvasOrBodyHitTesting() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("compound", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(10, 10),
                new Point2D(70, 10), new Point2D(70, 70),
                new Point2D(10, 70)));
        session.addPart(RoiPartOperation.SUBTRACT);
        addAndFinishPart(session, List.of(new Point2D(30, 30),
                new Point2D(50, 30), new Point2D(50, 50),
                new Point2D(30, 50)));
        session.addPart(RoiPartOperation.ADD);
        addAndFinishPart(session, List.of(new Point2D(31, 31),
                new Point2D(49, 31), new Point2D(49, 49),
                new Point2D(31, 49)));

        final var before = session.snapshot();
        final var roi = before.activeRoi().orElseThrow();
        final String maskBefore = maskSignature(roi);
        assertFalse(ManualRoiFootprint.containsSourcePixel(roi,
                40, 40, 100, 80),
                "a later ADD remains excluded by the finished SUBTRACT area");

        final var translateCalled = new AtomicReference<>(false);
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void translate(final String roiId,
                    final double dx, final double dy) {
                translateCalled.set(true);
                session.translate(roiId, dx, dy);
            }
        });
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var component = new JPanel();
        final var image = new BufferedImage(100, 80,
                BufferedImage.TYPE_INT_ARGB);
        final var graphics = image.createGraphics();
        layer.paint(graphics, screen, 0, 100, 80);
        graphics.dispose();
        assertEquals(0, image.getRGB(40, 40) >>> 24,
                "the later ADD leaves the subtraction hole transparent on canvas");

        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                40, 40), screen));
        assertFalse(layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED,
                42, 42), screen),
                "the subtracted body cannot start a whole-ROI drag");
        assertFalse(layer.release(mouse(component, MouseEvent.MOUSE_RELEASED,
                42, 42), screen));
        assertFalse(translateCalled.get());
        assertEquals(before, session.snapshot());
        assertEquals(maskBefore, maskSignature(
                session.snapshot().activeRoi().orElseThrow()));
    }

    @Test
    void trimInteractionsPreviewWholeTargetsAndKeepSourceSpaceDraftsAcrossDeactivation() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("ROI", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        for (final Point2D point : List.of(new Point2D(20, 20),
                new Point2D(60, 20), new Point2D(60, 60),
                new Point2D(20, 60))) {
            session.addVertex(point);
        }
        session.finishActivePart();
        final var before = session.snapshot();
        final var layer = new ManualRoiCanvasLayer();
        final var mapping = new PreviewMapping(100, 80, 100, 80);
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var component = new JPanel();
        final AtomicReference<Point2D> clickedPiece = new AtomicReference<>();
        final AtomicReference<Set<String>> selectedPieces = new AtomicReference<>();
        final AtomicReference<List<Point2D>> cut = new AtomicReference<>();
        layer.setState(before, mapping);
        layer.setEnabled(true);
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void previewRemoveAt(final Point2D sourcePoint) {
                clickedPiece.set(sourcePoint);
            }

            @Override
            public void previewRemoveSelected(final Set<String> ids) {
                selectedPieces.set(Set.copyOf(ids));
            }

            @Override
            public void previewCut(final List<Point2D> sourceVertices) {
                cut.set(List.copyOf(sourceVertices));
            }
        });

        layer.setTrimMode(ManualRoiTrimMode.REMOVE_PIECES);
        assertTrue(layer.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                40, 40), screen));
        assertTrue(layer.release(mouse(component, MouseEvent.MOUSE_RELEASED,
                40, 40), screen));
        assertTrue(clickedPiece.get() != null,
                "clicking a piece requests a component preview");
        assertEquals(before, session.snapshot(),
                "preview gestures must not mutate the ROI");

        layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 10, 10), screen);
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 70, 70), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 70, 70), screen);
        assertEquals(4, selectedPieces.get().size(),
                "a rectangle selection previews all selected dots together");
        final Set<String> selected = layer.selectedVertexIds();
        layer.setBoxSelectionEnabled(false);
        layer.setEnabled(false);
        assertEquals(selected, layer.selectedVertexIds(),
                "stage deactivation and leaving box selection preserve ROI dots");
        assertEquals(selected.stream().sorted().toList(),
                layer.workspaceSnapshot().selectedVertexIds(),
                "a remove-dots draft retains its targeted component selection");
        assertEquals(before, session.snapshot());
        assertThrows(IllegalArgumentException.class,
                () -> layer.restoreSelectedVertexIds(Set.of("missing")),
                "restore validates active-ROI ids without moving vertices");

        layer.setEnabled(true);
        layer.setTrimMode(ManualRoiTrimMode.CUT_RECTANGLE);
        layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 35, 0), screen);
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 45, 79), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 45, 79), screen);
        assertEquals(4, cut.get().size());
        assertTrue(layer.workspaceSnapshot().cutReady());
        assertEquals(before, session.snapshot());

        layer.setEnabled(false);
        final var saved = layer.workspaceSnapshot();
        final var restored = new ManualRoiCanvasLayer();
        restored.setState(before, mapping);
        restored.restoreWorkspace(saved);
        assertEquals(saved, restored.workspaceSnapshot(),
                "a cut draft remains in source coordinates across stage changes");
        assertFalse(restored.enabled(),
                "restoring a draft does not activate its editing tools");
        assertFalse(restored.press(mouse(component, MouseEvent.MOUSE_PRESSED,
                40, 40), screen),
                "an inactive stage must not accept trim input");
        restored.setEnabled(true);
        assertEquals(before, session.snapshot());
    }

    @Test
    void polygonAndFreehandCutDraftsUseExplicitPreviewCallbacks() {
        final var session = new ReviewerRoiSession("S1", 100, 80);
        session.newPolygon("ROI", ReviewerRoiSide.LEFT,
                RoiPartOperation.ADD);
        for (final Point2D point : List.of(new Point2D(10, 10),
                new Point2D(80, 10), new Point2D(80, 70),
                new Point2D(10, 70))) {
            session.addVertex(point);
        }
        session.finishActivePart();
        final var before = session.snapshot();
        final var layer = new ManualRoiCanvasLayer();
        layer.setState(before, new PreviewMapping(100, 80, 100, 80));
        layer.setEnabled(true);
        final var screen = ScreenMapping.fit(100, 80, 100, 80);
        final var component = new JPanel();
        final AtomicReference<List<Point2D>> cut = new AtomicReference<>();
        layer.setListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void previewCut(final List<Point2D> sourceVertices) {
                cut.set(List.copyOf(sourceVertices));
            }
        });

        layer.setTrimMode(ManualRoiTrimMode.CUT_POLYGON);
        click(layer, component, screen, 20, 20);
        click(layer, component, screen, 45, 20);
        click(layer, component, screen, 45, 45);
        assertTrue(layer.finishCutDraft());
        assertEquals(3, cut.get().size());
        assertEquals(ManualRoiTrimMode.CUT_POLYGON,
                layer.workspaceSnapshot().mode());
        assertEquals(before, session.snapshot());

        layer.setTrimMode(ManualRoiTrimMode.CUT_FREEHAND);
        cut.set(null);
        layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, 20, 20), screen);
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 45, 20), screen);
        layer.drag(mouse(component, MouseEvent.MOUSE_DRAGGED, 45, 45), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, 20, 45), screen);
        assertTrue(cut.get().size() >= 3);
        assertEquals(ManualRoiTrimMode.CUT_FREEHAND,
                layer.workspaceSnapshot().mode());
        assertTrue(layer.workspaceSnapshot().cutReady());
        assertEquals(before, session.snapshot());
    }

    private static void click(final ManualRoiCanvasLayer layer,
            final JPanel component, final ScreenMapping screen,
            final int x, final int y) {
        layer.press(mouse(component, MouseEvent.MOUSE_PRESSED, x, y), screen);
        layer.release(mouse(component, MouseEvent.MOUSE_RELEASED, x, y), screen);
    }

    private static ReviewerRoiSession rectangleSession(
            final String name, final int width, final int height,
            final List<Point2D> points) {
        final var session = new ReviewerRoiSession("S1", width, height);
        session.newPolygon(name, ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        addAndFinishPart(session, points);
        return session;
    }

    private static void addAndFinishPart(
            final ReviewerRoiSession session,
            final List<Point2D> points) {
        for (final Point2D point : points) {
            session.addVertex(point);
        }
        session.finishActivePart();
    }

    private static String maskSignature(
            final org.atlasalign.application.roi.ReviewerRoi roi) {
        final ManualRoiFootprint footprint = ManualRoiFootprint.rasterize(
                roi, 100, 80);
        return footprint.bounds() + ":" + footprint.cropMask();
    }

    private static void assertMaskEquals(
            final org.atlasalign.application.roi.ReviewerRoi expected,
            final org.atlasalign.application.roi.ReviewerRoi actual) {
        assertEquals(maskSignature(expected), maskSignature(actual));
    }

    private static MouseEvent mouse(JPanel panel, int type, int x, int y) {
        return mouse(panel, type, x, y, 0);
    }

    private static MouseEvent mouse(
            final JPanel panel, final int type, final int x, final int y,
            final int modifiers) {
        return new MouseEvent(panel, type, 0, modifiers, x, y, 1, false,
                MouseEvent.BUTTON1);
    }
}
