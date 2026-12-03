package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;

import ij.gui.Roi;
import java.awt.Component;
import java.awt.Container;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.*;
import org.atlasalign.application.*;
import org.atlasalign.application.roi.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualRoiImportLifecycleTest {
    @Test void cancellationClosureAndNewerEditsPreventLateImportInstallation() throws Exception {
        for (String action : new String[]{"cancel","close","edit"}) {
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var before = new java.util.concurrent.atomic.AtomicReference<ReviewerRoiSession.Snapshot>();
            var expected = new java.util.concurrent.atomic.AtomicReference<ReviewerRoiSession.Snapshot>();
            final SwingReviewPanel[] owner = {null};
            final ManualRoiEditorPanel[] editor = {null};
            SwingUtilities.invokeAndWait(() -> {
                var basis=ReviewPluginFixtures.segmentedScaledAtlasBasis();
                var controller=new ReviewController(new AlignmentReviewSession(basis),
                        ReviewPluginFixtures.segmentedPreview(),ReviewPluginFixtures::plane,
                        () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(),basis.atlas()),
                        Runnable::run,Runnable::run);
                owner[0]=new SwingReviewPanel(controller); controller.attach(owner[0]);
                editor[0]=(ManualRoiEditorPanel)findType(owner[0],ManualRoiEditorPanel.class);
                var session=owner[0].manualRoiSessionForTests();
                before.set(session.snapshot());
                Roi blocked = new Roi(2,2,5,5) {
                    @Override public boolean contains(int x,int y) {
                        started.countDown();
                        try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
                        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new RuntimeException(error); }
                        return super.contains(x,y);
                    }
                };
                editor[0].startRoiImport(new Roi[]{blocked},ReviewerRoiSide.LEFT);
            });
            assertTrue(started.await(5,TimeUnit.SECONDS),"mask checking must start off the EDT");
            SwingUtilities.invokeAndWait(() -> {
                if(action.equals("cancel")) ((JButton)find(owner[0],"manualRoiCancelImport")).doClick();
                if(action.equals("close")) editor[0].closeBackgroundTasks();
                if(action.equals("edit")) {
                    var session=owner[0].manualRoiSessionForTests();
                    session.newPolygon("Newer draft",ReviewerRoiSide.LEFT,RoiPartOperation.ADD);
                    session.addVertex(new Point2D(1,1));
                }
                expected.set(owner[0].manualRoiSessionForTests().snapshot());
            });
            release.countDown();
            // Let doInBackground and the queued done callback drain before asserting.
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(System.nanoTime()<deadline) {
                var finished=new java.util.concurrent.atomic.AtomicBoolean();
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        var field=ManualRoiEditorPanel.class.getDeclaredField("importWorker");field.setAccessible(true);
                        var worker=(SwingWorker<?,?>)field.get(editor[0]);
                        finished.set(worker==null||worker.isDone());
                    } catch(ReflectiveOperationException error) { throw new RuntimeException(error); }
                });
                if(finished.get()) break;
                Thread.sleep(20);
            }
            Thread.sleep(80);
            SwingUtilities.invokeAndWait(() -> {
                assertEquals(expected.get(),owner[0].manualRoiSessionForTests().snapshot(),action);
                if(!action.equals("edit")) assertEquals(before.get(),expected.get());
                editor[0].closeBackgroundTasks();owner[0].canvas().dispose();
            });
        }
    }
    private static Component find(Container root,String name) {
        for(Component child:root.getComponents()) {
            if(name.equals(child.getName()))return child;
            if(child instanceof Container container) {var found=find(container,name);if(found!=null)return found;}
        } return null;
    }
    private static Component findType(Container root,Class<?> type) {
        for(Component child:root.getComponents()) {
            if(type.isInstance(child))return child;
            if(child instanceof Container container) {var found=findType(container,type);if(found!=null)return found;}
        } return null;
    }
}
