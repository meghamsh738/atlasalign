package org.atlasalign.plugin;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import ij.ImagePlus;
import ij.gui.Roi;
import ij.process.ByteProcessor;
import java.nio.file.Path;
import java.util.List;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.batch.BatchInputFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scijava.plugin.Parameter;

class BatchReviewCommandTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void highlightedLastMarkerDoesNotLimitDefaultImport() {
        final Roi[] all = new Roi[9];
        for (int i = 0; i < all.length; i++) {
            all[i] = new Roi(i * 10, 0, 8, 8);
            all[i].setName("Section " + (i + 1));
        }
        assertEquals(List.of(all), BatchReviewCommand.selectMarkers(all,
                new int[] {8}, false));
        assertEquals(List.of(all[8]), BatchReviewCommand.selectMarkers(all,
                new int[] {8}, true));
        assertEquals(List.of(all[1], all[5]), BatchReviewCommand.selectMarkers(all,
                new int[] {1, 5}, true));
    }

    @Test
    void selectedOnlyNeverSilentlyFallsBackToAllMarkers() throws Exception {
        assertThrows(IllegalArgumentException.class, () ->
                BatchReviewCommand.selectMarkers(new Roi[] {new Roi(0, 0, 5, 5)},
                        new int[0], true));
        final var field = BatchReviewCommand.class.getDeclaredField("selectedMarkersOnly");
        field.setAccessible(true);
        assertFalse(field.getBoolean(new BatchReviewCommand()));
        assertFalse(field.getAnnotation(Parameter.class).persist());
    }

    @Test
    void emptyWholeSlideMarkerImportCreatesReloadableSourceOnlyProject() throws Exception {
        final ImagePlus image = new ImagePlus("unmarked-slide.tif",
                new ByteProcessor(64, 48));
        final BatchInputFactory factory = new BatchInputFactory();
        final var before = new ImagePlusSourceImage(image).snapshot();
        final var items = BatchReviewCommand.markedItems(factory, image,
                new Roi[0], new int[0], false, 264, 0);
        final var source = factory.wholeSlideSource(image);
        final var project = new org.atlasalign.plugin.batch.BatchProjectSession(
                "unmarked slide", temporaryDirectory.resolve("unmarked-slide"),
                items, List.of(source));

        assertTrue(items.isEmpty());
        final var saved = new ObjectMapper().readTree(
                project.projectFile().toFile());
        assertEquals(0, saved.path("sections").size());
        assertEquals(1, saved.path("sourceRecords").size());
        final var restored = new org.atlasalign.plugin.batch.BatchProjectLoader()
                .load(project.projectFile(), List.of(image));
        assertTrue(new ObjectMapper().readTree(restored.projectFile().toFile())
                .path("sections").isEmpty());
        assertEquals(before, new ImagePlusSourceImage(image).snapshot());
        assertThrows(IllegalArgumentException.class, () ->
                BatchReviewCommand.markedItems(factory, image, new Roi[0],
                        new int[0], true, 264, 0));
    }
}
