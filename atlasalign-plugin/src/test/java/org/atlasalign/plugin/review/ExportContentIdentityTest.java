package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.atlasalign.application.*;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.*;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.export.*;
import org.junit.jupiter.api.Test;

class ExportContentIdentityTest {
    @Test void selectionVisibilityAndExactUndoDoNotStaleManualOutputs() {
        var basis = ReviewPluginFixtures.basis();
        var rois = rois(); var controller = controller(basis);
        var union = new AtomicBoolean(false);
        controller.bindRoiSnapshots(rois::snapshot);
        controller.bindManualExportOptions(union::get);
        controller.bindManualExportSource("section.tif", Optional.empty());
        var exported = controller.captureExportContext();
        var first = rois.snapshot().rois().get(0);
        var masks = rois.snapshot().rois().stream().map(roi -> ManualRoiFootprint.rasterize(roi, 100, 80).maskBytes()).toList();
        rois.select(first.id()); rois.setVisible(first.id(), false);
        assertTrue(controller.isExportCurrent(exported));
        assertNotEquals(exported.rois(), Optional.of(rois.snapshot()), "editor state still changes/save history is independent");
        rois.rename(first.id(), "Changed"); assertFalse(controller.isExportCurrent(exported));
        rois.undo(); assertTrue(controller.isExportCurrent(exported));
        rois.setSelectedForExport(first.id(), false); assertFalse(controller.isExportCurrent(exported));
        rois.undo(); assertTrue(controller.isExportCurrent(exported));
        rois.translate(first.id(), 1, 0); assertFalse(controller.isExportCurrent(exported));
        rois.undo(); assertTrue(controller.isExportCurrent(exported));
        union.set(true); assertFalse(controller.isExportCurrent(exported));
        union.set(false); assertTrue(controller.isExportCurrent(exported));
        for (int i=0;i<masks.size();i++) assertArrayEquals(masks.get(i),
                ManualRoiFootprint.rasterize(rois.snapshot().rois().get(i),100,80).maskBytes());
        controller.close();
    }

    @Test void manualIdentityIncludesSourceScopeAndProvenanceButNotIndependentAtlasEdits() {
        var basis = ReviewPluginFixtures.basis(); var controller = controller(basis); var rois = rois();
        controller.bindRoiSnapshots(rois::snapshot);
        var captured = controller.captureExportContext();
        controller.setCoronalLevel(241);
        assertTrue(controller.isExportCurrent(captured), "independent polygons do not move with current atlas");
        controller.bindManualExportSource("renamed.tif", Optional.empty());
        assertFalse(controller.isExportCurrent(captured));
        controller.bindManualExportSource("", Optional.empty());
        assertTrue(controller.isExportCurrent(captured));
        var identity = (ManualRoiExportIdentity) captured.outputIdentity();
        var otherSource = new org.atlasalign.core.SourceImageSnapshot(identity.source().metadata(), "f".repeat(64));
        assertNotEquals(identity, ManualRoiExportIdentity.capture(otherSource, identity.registration(),
                rois.snapshot(), identity.selection(), identity.combinedUnion()));
        assertNotEquals(identity, identity.withSourceContext("", Optional.of(
                new ManualRoiExportService.ParentSourceContext("slide", "e".repeat(64), 200, 160, 20, 30))));
        controller.close();
    }

    @Test void atlasIdentityIncludesAlignmentRegionsAndOutputFlagsAndRecoversAfterUndo() {
        var basis=ReviewPluginFixtures.basis(); var controller=controller(basis);
        var region = new ExportRegionSelection(1,"DG","Dentate gyrus",true,Set.of(1,2));
        var options = new ReviewController.AtlasExportOptions(List.of(region), SourceSpaceExportOptions.canonicalOnly(false));
        var current = new java.util.concurrent.atomic.AtomicReference<>(options);
        controller.bindAtlasExportOptions(current::get);
        var captured=controller.captureAtlasExportContext(options);
        assertTrue(controller.isExportCurrent(captured));
        controller.setCoronalLevel(241); assertFalse(controller.isExportCurrent(captured));
        controller.undo(); assertTrue(controller.isExportCurrent(captured));
        current.set(new ReviewController.AtlasExportOptions(List.of(region), new SourceSpaceExportOptions(false,true,false)));
        assertFalse(controller.isExportCurrent(captured));
        current.set(new ReviewController.AtlasExportOptions(List.of(new ExportRegionSelection(1,"DG","Dentate gyrus",false,Set.of(1))), options.outputs()));
        assertFalse(controller.isExportCurrent(captured));
        assertFalse(controller.isExportCurrent(new ReviewController.ExportContext(0,Optional.empty(),controller.exportSelection())));
        controller.close();
    }

    private static ReviewerRoiSession rois() {
        var rois=new ReviewerRoiSession("section",100,80);
        for(int offset:List.of(0,20)) {
            rois.newPolygon("ROI "+offset,ReviewerRoiSide.LEFT,RoiPartOperation.ADD);
            rois.addVertex(new Point2D(1+offset,1)); rois.addVertex(new Point2D(10+offset,1));
            rois.addVertex(new Point2D(1+offset,10)); rois.finishActivePart();
        }
        return rois;
    }
    private static ReviewController controller(final AlignmentReviewBasis basis) {
        return new ReviewController(new AlignmentReviewSession(basis),ReviewPluginFixtures.preview(),ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(),basis.atlas()),Runnable::run,Runnable::run);
    }
}
