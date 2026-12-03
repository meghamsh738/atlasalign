package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import javax.swing.*;
import org.atlasalign.application.*;
import org.atlasalign.application.roi.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualRoiSelectionTest {
    @Test void multiSelectionSurvivesRefreshAndDeletesAsOneUndo() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var basis=ReviewPluginFixtures.segmentedScaledAtlasBasis();
            var controller=new ReviewController(new AlignmentReviewSession(basis),
                    ReviewPluginFixtures.segmentedPreview(),ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(),basis.atlas()),
                    Runnable::run,Runnable::run);
            var panel=new SwingReviewPanel(controller);controller.attach(panel);
            var session=panel.manualRoiSessionForTests();
            String a=session.newPolygon("A",ReviewerRoiSide.LEFT,RoiPartOperation.ADD);
            session.addVertex(new Point2D(1,1));session.addVertex(new Point2D(10,1));session.addVertex(new Point2D(1,10));
            session.finishActivePart();String b=session.duplicate(a);session.duplicate(a);
            var before=session.snapshot().rois();
            var masks=before.stream().map(roi -> ManualRoiFootprint.rasterize(roi,
                    session.snapshot().sourceWidth(),session.snapshot().sourceHeight()).maskBytes()).toList();
            JList<?> list=(JList<?>)find(panel,"manualRoiList");
            list.setSelectedIndices(new int[]{0,2});
            assertArrayEquals(new int[]{0,2},list.getSelectedIndices());
            controller.setCoronalLevel(controller.state().content().coronalLevel().zeroBasedAnteriorPosteriorIndex()+1);
            assertArrayEquals(new int[]{0,2},list.getSelectedIndices());
            ((JButton)find(panel,"manualRoiDeleteSelected")).doClick();
            assertEquals(java.util.List.of(b),session.snapshot().rois().stream().map(ReviewerRoi::id).toList());
            ((JButton)find(panel,"manualRoiUndo")).doClick();
            assertEquals(before,session.snapshot().rois());
            for(int i=0;i<before.size();i++) assertArrayEquals(masks.get(i),
                    ManualRoiFootprint.rasterize(session.snapshot().rois().get(i),
                            session.snapshot().sourceWidth(),session.snapshot().sourceHeight()).maskBytes());
        });
    }
    @Test void selectedRoiControlsStayFixedWhileToolsScrollAtEverySupportedSize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var basis=ReviewPluginFixtures.segmentedScaledAtlasBasis();
            var controller=new ReviewController(new AlignmentReviewSession(basis),
                    ReviewPluginFixtures.segmentedPreview(),ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(),basis.atlas()),
                    Runnable::run,Runnable::run);
            var panel=new SwingReviewPanel(controller);controller.attach(panel);
            ((JButton)find(panel,"workflowStep4")).doClick();
            var session=panel.manualRoiSessionForTests();
            for(int i=0;i<20;i++) {
                session.newPolygon("Section 20 · Channel 3 · Long anatomical region name " + i,
                        ReviewerRoiSide.BILATERAL,RoiPartOperation.ADD);
                session.addVertex(new Point2D(1.25,1.5));
                session.addVertex(new Point2D(10.25,1.5));
                session.addVertex(new Point2D(1.25,10.5));
                session.finishActivePart();
            }
            var before=session.snapshot();
            var fixed=(JComponent)find(panel,"manualRoiFixedSelectionControls");
            var tools=(JScrollPane)find(panel,"workflowStage4Scroll");
            for(var size:java.util.List.of(new java.awt.Dimension(1024,768),
                    new java.awt.Dimension(1280,800),new java.awt.Dimension(1920,1080))) {
                panel.setSize(size);
                for(int i=0;i<6;i++)layout(panel);
                java.awt.Rectangle previous=null;
                for(int position: new int[]{0,tools.getViewport().getViewSize().height/2,
                        tools.getViewport().getViewSize().height}) {
                    tools.getVerticalScrollBar().setValue(position);
                    for(String name:java.util.List.of("manualRoiListScroll","manualRoiName",
                            "manualRoiSide","manualRoiVisible","manualRoiIncludeInExport",
                            "manualRoiDuplicate","manualRoiDeleteSelected")) {
                        var control=(JComponent)find(panel,name);
                        assertTrue(SwingUtilities.isDescendingFrom(control,fixed),name);
                        assertFalse(SwingUtilities.isDescendingFrom(control,tools),name);
                        var bounds=SwingUtilities.convertRectangle(control.getParent(),control.getBounds(),panel);
                        assertTrue(bounds.width>0&&bounds.height>0,name+" has no usable size");
                        assertTrue(new java.awt.Rectangle(size).contains(bounds),name+" outside "+size+": "+bounds);
                        assertEquals(new java.awt.Rectangle(0,0,control.getWidth(),control.getHeight()),
                                control.getVisibleRect(),name+" is clipped by a fixed-panel ancestor");
                    }
                    var delete=find(panel,"manualRoiDeleteSelected");
                    var bounds=SwingUtilities.convertRectangle(delete.getParent(),delete.getBounds(),panel);
                    if(previous!=null)assertEquals(previous,bounds,"Tools scrolling must not move Delete");
                    previous=bounds;
                }
            }
            assertEquals(before,session.snapshot(),"Reparenting, resizing and scrolling must not edit ROI state");
            ((JList<?>)find(panel,"manualRoiList")).setSelectedIndices(new int[]{0,2,5});
            assertEquals("Delete 3 ROIs",((JButton)find(panel,"manualRoiDeleteSelected")).getText());
            assertTrue(((JTextArea)find(panel,"manualRoiSelectionContext")).getText().contains("Fields edit only this ROI"));
        });
    }
    @Test void creatingRoiKeepsGuideControlsInView() throws Exception {
        final JScrollPane[] inspector = {null};
        SwingUtilities.invokeAndWait(() -> {
            var basis=ReviewPluginFixtures.segmentedScaledAtlasBasis();
            var controller=new ReviewController(new AlignmentReviewSession(basis),
                    ReviewPluginFixtures.segmentedPreview(),ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(),basis.atlas()),
                    Runnable::run,Runnable::run);
            var panel=new SwingReviewPanel(controller);controller.attach(panel);
            ((JButton)find(panel,"workflowStep4")).doClick();
            panel.setSize(1280,800);
            for(int i=0;i<5;i++) layout(panel);
            inspector[0]=(JScrollPane)find(panel,"workflowStage4Scroll");
            inspector[0].getViewport().setViewPosition(new java.awt.Point(0,0));
            var session=panel.manualRoiSessionForTests();
            session.newPolygon("New ROI",ReviewerRoiSide.LEFT,RoiPartOperation.ADD);
            session.addVertex(new Point2D(1,1));session.addVertex(new Point2D(10,1));session.addVertex(new Point2D(1,10));
            session.finishActivePart();
        });
        // Drain deferred caret visibility requests as well as model listeners.
        SwingUtilities.invokeAndWait(() -> {});
        SwingUtilities.invokeAndWait(() -> assertEquals(0,inspector[0].getViewport().getViewPosition().y));
    }
    private static void layout(Container c) {
        c.invalidate();c.doLayout();
        for(Component child:c.getComponents()) if(child instanceof Container cc)layout(cc);
    }

    private static Component find(Container root,String name) {
        for(Component c:root.getComponents()) {
            if(name.equals(c.getName())) return c;
            if(c instanceof Container child) { Component f=find(child,name); if(f!=null)return f; }
        }
        return null;
    }
}
