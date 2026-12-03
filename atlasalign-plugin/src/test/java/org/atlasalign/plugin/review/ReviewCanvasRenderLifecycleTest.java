package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.junit.jupiter.api.Test;

class ReviewCanvasRenderLifecycleTest {
    @Test
    void unchangedModelsReuseTheOverlayAndGeometryChangesInvalidateIt() throws Exception {
        var executor = new ManualExecutor();
        var context = context(executor);
        try {
            assertEquals(1, executor.queued());
            SwingUtilities.invokeAndWait(() -> {
                for (int i = 0; i < 5; i++) context.canvas().setModel(context.model().get());
            });
            assertEquals(1, executor.queued());
            executor.runAll(); drainEdt();
            Object paths = field(context.canvas(), "renderPaths");
            Object overlay = field(context.canvas(), "overlayImage");
            assertNotNull(paths); assertNotNull(overlay);
            var before = context.controller().state();
            SwingUtilities.invokeAndWait(() -> context.canvas().setModel(context.model().get()));
            assertEquals(0, executor.queued());
            assertSame(paths, field(context.canvas(), "renderPaths"));
            assertSame(overlay, field(context.canvas(), "overlayImage"));
            assertEquals(before, context.controller().state());
            SwingUtilities.invokeAndWait(() -> context.controller().translate(1, 1));
            assertNull(field(context.canvas(), "renderPaths"));
            assertNull(field(context.canvas(), "overlayImage"));
            executor.runAll(); drainEdt();
            assertNotSame(paths, field(context.canvas(), "renderPaths"));
            assertEquals(field(context.canvas(), "requestedRenderKey"),
                    field(context.canvas(), "installedRenderKey"));
        } finally { close(context); }
    }

    @Test
    void pendingRendersAreCoalescedAndTemporaryRemovalDoesNotCloseTheWorker() throws Exception {
        var executor = new ManualExecutor();
        var context = context(executor);
        try {
            SwingUtilities.invokeAndWait(() -> {
                context.canvas().setDeformationGridVisible(true);
                context.canvas().setDeformationGridVisible(false);
                context.canvas().setOuterBoundariesOnly(true);
                context.canvas().setOuterBoundariesOnly(false);
                context.canvas().removeNotify();
            });
            assertFalse(executor.isShutdown());
            assertEquals(1, executor.queued());
            executor.runAll(); drainEdt();
            assertEquals(1, executor.executed);
            assertEquals(field(context.canvas(), "requestedRenderKey"),
                    field(context.canvas(), "installedRenderKey"));
            assertNotNull(field(context.canvas(), "overlayImage"));
        } finally { close(context); }
    }

    @Test
    void unchangedModelWaitsForQueuedEdtPublicationWithoutAnotherRender() throws Exception {
        var executor = new ManualExecutor();
        var context = context(executor);
        try {
            SwingUtilities.invokeAndWait(() -> {
                executor.runAll();
                // The completed result is queued behind this EDT action.
                // The unchanged model must continue waiting for that result.
                for (int i = 0; i < 5; i++) {
                    context.canvas().setModel(context.model().get());
                }
                assertEquals(0, executor.queued());
                assertEquals(1, executor.executed);
            });
            drainEdt();
            assertNotNull(field(context.canvas(), "overlayImage"));
            assertNotNull(field(context.canvas(), "renderPaths"));
            assertEquals(field(context.canvas(), "requestedRenderKey"),
                    field(context.canvas(), "installedRenderKey"));
            assertNull(field(context.canvas(), "scheduledRenderKey"));
        } finally { close(context); }
    }

    @Test
    void permanentCloseDiscardsQueuedPublicationAndRejectsNewRendering() throws Exception {
        var executor = new ManualExecutor();
        var context = context(executor);
        SwingUtilities.invokeAndWait(() -> {
            // Finish rendering while the EDT cannot yet consume its publication.
            executor.runAll();
            context.canvas().dispose();
            context.canvas().dispose();
            context.canvas().setModel(context.model().get());
            context.canvas().setRegionInspectionEnabled(true);
        });
        drainEdt();
        assertTrue(executor.isShutdown());
        assertEquals(0, executor.queued());
        assertNull(field(context.canvas(), "renderPaths"));
        assertNull(field(context.canvas(), "overlayImage"));
        assertNull(field(context.canvas(), "installedRenderKey"));
        close(context);
    }

    @Test
    void closingTheProductionPanelShutsDownAndTerminatesItsRenderWorker() throws Exception {
        final SwingReviewPanel[] panel = {null};
        final ReviewController[] controller = {null};
        SwingUtilities.invokeAndWait(() -> {
            controller[0] = controller();
            panel[0] = new SwingReviewPanel(controller[0]);
            controller[0].attach(panel[0]);
        });
        var executor = (ExecutorService) field(panel[0].canvas(), "renderExecutor");
        executor.submit(() -> { }).get(10, TimeUnit.SECONDS); drainEdt();
        SwingUtilities.invokeAndWait(controller[0]::close);
        assertTrue(executor.isShutdown());
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
    }

    private static ReviewController controller() {
        var basis = ReviewPluginFixtures.scaledAtlasBasis();
        return new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
    }

    private static Context context(ManualExecutor executor) throws Exception {
        var result = new AtomicReference<Context>();
        SwingUtilities.invokeAndWait(() -> {
            var controller = controller();
            var canvas = new ReviewCanvas(controller, executor);
            var model = new AtomicReference<ReviewViewModel>();
            canvas.setSize(820, 400);
            controller.attach(new ReviewView() {
                public void render(ReviewViewModel next) { model.set(next); canvas.setModel(next); }
                public void showError(String title, String message) { fail(title + ": " + message); }
                public void reviewClosed() { canvas.dispose(); }
            });
            result.set(new Context(controller, canvas, model));
        });
        return result.get();
    }

    private static void close(Context context) throws Exception {
        SwingUtilities.invokeAndWait(context.controller()::close);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void drainEdt() throws Exception { SwingUtilities.invokeAndWait(() -> { }); }

    private record Context(ReviewController controller, ReviewCanvas canvas,
            AtomicReference<ReviewViewModel> model) { }

    private static final class ManualExecutor extends AbstractExecutorService {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private boolean shutdown;
        private int executed;
        public void execute(Runnable task) {
            if (shutdown) throw new RejectedExecutionException();
            tasks.add(task);
        }
        int queued() { return tasks.size(); }
        void runAll() { while (!tasks.isEmpty()) { executed++; tasks.remove().run(); } }
        public void shutdown() { shutdown = true; }
        public List<Runnable> shutdownNow() {
            shutdown = true; var pending = List.copyOf(tasks); tasks.clear(); return pending;
        }
        public boolean isShutdown() { return shutdown; }
        public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }
}
