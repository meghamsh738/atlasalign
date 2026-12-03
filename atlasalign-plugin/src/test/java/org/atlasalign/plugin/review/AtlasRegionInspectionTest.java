package org.atlasalign.plugin.review;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicReference;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;
class AtlasRegionInspectionTest {
    @Test void aDelayedHoverResultCannotReappearAfterInspectorIsTurnedOff() throws Exception {
        var basis = ReviewPluginFixtures.scaledAtlasBasis();
        var controller = new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        var canvas = new ReviewCanvas(controller);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            canvas.setSize(800, 600);
            controller.attach(new ReviewView() {
                public void render(ReviewViewModel value) { canvas.setModel(value); }
                public void showError(String title, String message) { fail(message); }
                public void reviewClosed() { }
            });
            canvas.setSingleTissuePane(true);
            canvas.fitTissueView();
        });
        var workerField = ReviewCanvas.class.getDeclaredField("renderExecutor"); workerField.setAccessible(true);
        var worker = (java.util.concurrent.ExecutorService) workerField.get(canvas);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        worker.submit(() -> { entered.countDown(); try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); } });
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        var inspect = ReviewCanvas.class.getDeclaredMethod("inspectAtPointer"); inspect.setAccessible(true);
        var result = ReviewCanvas.class.getDeclaredField("inspectedRegion"); result.setAccessible(true);
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                canvas.setRegionInspectionEnabled(true);
                var point = canvas.sourceScreenMapping().previewToScreen(new Point2D(20, 20));
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_MOVED,
                        0, 0, (int) point.x(), (int) point.y(), 0, false, java.awt.event.MouseEvent.NOBUTTON));
                try { inspect.invoke(canvas); } catch (ReflectiveOperationException ex) { throw new RuntimeException(ex); }
                canvas.setRegionInspectionEnabled(false);
            });
        } finally { release.countDown(); }
        worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
        javax.swing.SwingUtilities.invokeAndWait(() -> {});
        assertNull(result.get(canvas), "late background result must not restore a stale name/highlight");
        assertEquals(0, controller.state().contentRevision());
        javax.swing.SwingUtilities.invokeAndWait(controller::close);
    }

    @Test void nearestLabelFollowsInstalledTransformAndNeverMutatesTheReview() {
        var basis = ReviewPluginFixtures.scaledAtlasBasis();
        var controller = new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        var view = new AtomicReference<ReviewViewModel>();
        controller.attach(new ReviewView() {
            public void render(ReviewViewModel model) { view.set(model); }
            public void showError(String title, String message) { fail(message); }
            public void reviewClosed() { }
        });
        var before = controller.state();
        assertEquals(1, ReviewCanvas.inspectionRegionId(view.get(), new Point2D(20, 20), false));
        assertEquals(2, ReviewCanvas.inspectionRegionId(view.get(), new Point2D(60, 20), false));
        assertEquals(0, ReviewCanvas.inspectionRegionId(view.get(), new Point2D(0, 0), false));
        assertEquals(0, ReviewCanvas.inspectionRegionId(view.get(), new Point2D(-1, 20), false));
        assertEquals(before, controller.state());
        controller.translate(5, 3);
        var moved = controller.state();
        assertEquals(1, ReviewCanvas.inspectionRegionId(view.get(), new Point2D(25, 23), false));
        assertEquals(moved, controller.state());
        assertFalse(controller.isAccepted());
        controller.close();
    }
}
