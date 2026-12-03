package org.atlasalign.plugin.batch;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.Point2D;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.export.ManualRoiExportIdentity;
import org.junit.jupiter.api.Test;

class BatchExportIdentityTest {
    @Test void batchAndSingleUseTheSameExactOutputIdentityAndRecoverAfterUndo() throws Exception {
        var image=BatchCheckpointFixtures.image(true);
        var section=section(image);
        var rois=BatchCheckpointFixtures.rois(section,"DG");
        var selection=new ExportSelection(List.of(2),2,1);
        var source=new ImagePlusSourceImage(image).snapshot();
        var identity=ManualRoiExportIdentity.capture(source,new RegistrationInput(2,2,1),rois.snapshot(),selection,false);
        var progress=BatchSectionProgress.initial().review(0,false,rois.snapshot(),selection,null,BatchSectionProgress.SaveState.UNSAVED)
                .withManualOutputIdentity(identity).withBatchSourceName("section.tif");
        var single=progress.withExport(new BatchSectionProgress.ExportStamp(0,identity.roiContentSha256(),selection,"/exports/one",identity));
        assertEquals(BatchSectionProgress.ExportState.CURRENT,single.exportState());
        rois.setVisible(rois.snapshot().rois().get(0).id(),false);
        var afterVisibility=single.review(50,false,rois.snapshot(),selection,null,BatchSectionProgress.SaveState.DIRTY)
                .withManualOutputIdentity(ManualRoiExportIdentity.capture(source,new RegistrationInput(2,2,1),rois.snapshot(),selection,false));
        assertEquals(BatchSectionProgress.ExportState.CURRENT,afterVisibility.exportState());
        rois.translate(rois.snapshot().rois().get(0).id(),1,0);
        var changed=afterVisibility.review(51,false,rois.snapshot(),selection,null,BatchSectionProgress.SaveState.DIRTY)
                .withManualOutputIdentity(ManualRoiExportIdentity.capture(source,new RegistrationInput(2,2,1),rois.snapshot(),selection,false));
        assertEquals(BatchSectionProgress.ExportState.STALE,changed.exportState());
        rois.undo();
        var restored=changed.review(52,false,rois.snapshot(),selection,null,BatchSectionProgress.SaveState.DIRTY)
                .withManualOutputIdentity(ManualRoiExportIdentity.capture(source,new RegistrationInput(2,2,1),rois.snapshot(),selection,false));
        assertEquals(BatchSectionProgress.ExportState.CURRENT,restored.exportState());
        var json=new ObjectMapper();
        assertEquals(restored,json.readValue(json.writeValueAsBytes(restored),BatchSectionProgress.class));
    }

    @Test void fixedBatchRecipeIncludesUnionAndSectionNameAndLegacyEvidenceStaysStale() {
        var image=BatchCheckpointFixtures.image(true);
        var section=section(image);
        var rois=BatchCheckpointFixtures.rois(section,"DG"); var selection=new ExportSelection(List.of(2),2,1);
        var identity=ManualRoiExportIdentity.capture(new ImagePlusSourceImage(image).snapshot(),new RegistrationInput(2,2,1),rois.snapshot(),selection,false)
                .withSourceContext("section.tif",Optional.empty());
        var progress=BatchSectionProgress.initial().review(0,false,rois.snapshot(),selection,null,BatchSectionProgress.SaveState.UNSAVED)
                .withManualOutputIdentity(identity).withBatchSourceName("section.tif");
        var legacy=progress.withExport(new BatchSectionProgress.ExportStamp(0,identity.roiContentSha256(),selection,"/exports/old"));
        assertEquals(BatchSectionProgress.ExportState.STALE,legacy.exportState());
        var batch=progress.withExport(new BatchSectionProgress.ExportStamp(0,identity.roiContentSha256(),selection,"/exports/batch",identity.withCombinedUnion(true),true));
        assertEquals(BatchSectionProgress.ExportState.CURRENT,batch.exportState(),"Batch always requests its union; a single-review checkbox does not change that recipe");
        assertEquals(BatchSectionProgress.ExportState.STALE,batch.withBatchSourceName("renamed.tif").exportState());
        var single=progress.withExport(new BatchSectionProgress.ExportStamp(0,identity.roiContentSha256(),selection,"/exports/single",identity));
        assertEquals(BatchSectionProgress.ExportState.STALE,single.withManualOutputIdentity(identity.withCombinedUnion(true)).exportState());
    }
    private static BatchSection section(final ij.ImagePlus image) {
        return new BatchSection("section","section",image.getTitle(),new ImagePlusSourceImage(image).snapshot().pixelSha256(),
                image.getWidth(),image.getHeight(),0,0,image.getWidth(),image.getHeight(),
                List.of(new Point2D(0,0),new Point2D(19,0),new Point2D(19,17),new Point2D(0,17)),240,BatchReviewStatus.PENDING,"");
    }
}
