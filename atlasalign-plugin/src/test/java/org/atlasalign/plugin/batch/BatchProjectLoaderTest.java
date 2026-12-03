package org.atlasalign.plugin.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ij.ImagePlus;
import ij.process.ByteProcessor;
import java.nio.file.Path;
import java.util.List;
import org.atlasalign.application.SlideSectionSuggester;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BatchProjectLoaderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void resumeReconnectsUnchangedOpenSourcesAndKeepsCompletedItems() {
        final ImagePlus first = new ImagePlus("first.tif",
                new ByteProcessor(20, 20));
        final ImagePlus second = new ImagePlus("second.tif",
                new ByteProcessor(18, 16));
        final List<BatchReviewItem> items = new BatchInputFactory()
                .openImages(List.of(first, second), 250, 2);
        final BatchProjectSession saved = new BatchProjectSession(
                "project", temporaryDirectory.resolve("project"), items);
        saved.setStatus("image-001", BatchReviewStatus.COMPLETE,
                "reviewed");
        saved.setStatus("image-002", BatchReviewStatus.REVIEW_OPEN,
                "window was open");
        saved.select(1);

        final BatchProjectSession restored = new BatchProjectLoader().load(
                saved.projectFile(), List.of(second, first));

        assertEquals(BatchReviewStatus.COMPLETE,
                restored.items().get(0).section().status());
        assertEquals(BatchReviewStatus.PENDING,
                restored.items().get(1).section().status());
        assertEquals("second.tif",
                restored.items().get(1).source().getTitle());
        assertEquals(1, restored.selectedIndex(), "Reopening returns to the last selected section");
    }

    @Test
    void resumeRejectsCalibrationChangesEvenWhenPixelsStillMatch() {
        final ImagePlus image = new ImagePlus("section.tif",
                new ByteProcessor(20, 20));
        image.getCalibration().pixelWidth = 0.65;
        image.getCalibration().setUnit("micron");
        final BatchProjectSession saved = new BatchProjectSession(
                "project", temporaryDirectory.resolve("calibrated"),
                new BatchInputFactory().openImages(
                        List.of(image), 250, 0));

        image.getCalibration().pixelWidth = 1.0;

        assertThrows(IllegalStateException.class,
                () -> new BatchProjectLoader().load(
                        saved.projectFile(), List.of(image)));
    }

    @Test
    void v2MigrationCreatesSeparateV3CopyAndPreservesTheBookmark() throws Exception {
        final ImagePlus image = new ImagePlus("legacy-v2.tif",
                new ByteProcessor(20, 20));
        final BatchProjectSession current = new BatchProjectSession(
                "legacy", temporaryDirectory.resolve("legacy"),
                new BatchInputFactory().openImages(List.of(image), 264, 0));
        final ObjectMapper mapper = new ObjectMapper();
        final ObjectNode v2 = (ObjectNode) mapper.readTree(
                current.projectFile().toFile());
        v2.put("schema", BatchProjectSession.V2_SCHEMA);
        v2.remove(List.of("sourceRecords", "proposals", "suggestionRules",
                "selectedProposalId"));
        final Path bookmark = current.projectDirectory().resolve(
                BatchProjectSession.V2_FILE_NAME);
        mapper.writerWithDefaultPrettyPrinter().writeValue(bookmark.toFile(), v2);
        final byte[] original = java.nio.file.Files.readAllBytes(bookmark);
        java.nio.file.Files.delete(current.projectFile());

        final BatchProjectSession restored = new BatchProjectLoader().load(
                bookmark, List.of(image));

        assertEquals(BatchProjectSession.FILE_NAME,
                restored.projectFile().getFileName().toString());
        assertTrue(java.nio.file.Files.isRegularFile(restored.projectFile()));
        assertEquals(BatchProjectSession.SCHEMA,
                mapper.readTree(restored.projectFile().toFile())
                        .path("schema").asText());
        assertEquals("legacy-v2.tif",
                restored.selected().section().sourceName());
        assertArrayEquals(original, java.nio.file.Files.readAllBytes(bookmark));
    }

    @Test
    void suggestionRulesPersistIndependentlyForEachSlideSource() throws Exception {
        final ImagePlus firstImage = new ImagePlus("slide-a.tif",
                new ByteProcessor(20, 20));
        final ImagePlus secondImage = new ImagePlus("slide-b.tif",
                new ByteProcessor(20, 20));
        final BatchInputFactory factory = new BatchInputFactory();
        final BatchSourceContext first = factory.wholeSlideSource(firstImage);
        final BatchSourceContext second = factory.wholeSlideSource(secondImage);
        final BatchProjectSession project = new BatchProjectSession("two slides",
                temporaryDirectory.resolve("two-slides"), List.of(),
                List.of(first, second));
        final SlideSuggestionRules firstRules = new SlideSuggestionRules(1,
                SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, 12_000);
        final SlideSuggestionRules secondRules = new SlideSuggestionRules(1,
                SlideSectionSuggester.Polarity.DARK_FOREGROUND, 48_000);

        project.setSuggestionRules(first.id(), firstRules);
        project.setSuggestionRules(second.id(), secondRules);
        final BatchProjectSession restored = new BatchProjectLoader().load(
                project.projectFile(), List.of(firstImage, secondImage));

        assertEquals(firstRules, restored.suggestionRules(first.id()));
        assertEquals(secondRules, restored.suggestionRules(second.id()));
        assertEquals(2, new ObjectMapper().readTree(restored.projectFile().toFile())
                .path("suggestionRulesBySource").size());
    }

    @Test
    void unfinishedMarkerDraftsRoundTripAndOlderCurrentDocumentsDefaultToEmpty()
            throws Exception {
        final ImagePlus firstImage = new ImagePlus("draft-a.tif",
                new ByteProcessor(40, 30));
        final ImagePlus secondImage = new ImagePlus("draft-b.tif",
                new ByteProcessor(50, 60));
        final BatchInputFactory factory = new BatchInputFactory();
        final BatchSourceContext first = factory.wholeSlideSource(firstImage);
        final BatchSourceContext second = factory.wholeSlideSource(secondImage);
        final BatchProjectSession project = new BatchProjectSession(
                "drafts", temporaryDirectory.resolve("drafts"), List.of(),
                List.of(first, second));
        final MarkerDraft polygon = MarkerDraft.polygon(first.id(), List.of(
                new Point2D(2, 3), new Point2D(27, 4), new Point2D(8, 22)));
        final MarkerDraft rectangle = MarkerDraft.rectangle(second.id(),
                new Point2D(11, 12), new Point2D(42, 51));
        project.setMarkerDraft(first.id(), polygon);
        project.setMarkerDraft(second.id(), rectangle);

        final BatchProjectSession restored = new BatchProjectLoader().load(
                project.projectFile(), List.of(firstImage, secondImage));

        assertEquals(polygon, restored.markerDraft(first.id()).orElseThrow());
        assertEquals(rectangle, restored.markerDraft(second.id()).orElseThrow());
        assertTrue(restored.items().isEmpty(),
                "Restored drafts do not create accepted sections");
        assertTrue(restored.proposals().isEmpty(),
                "Restored drafts do not create pending proposals");

        final ObjectMapper mapper = new ObjectMapper();
        final ObjectNode olderCurrent = (ObjectNode) mapper.readTree(
                project.projectFile().toFile());
        olderCurrent.remove("markerDrafts");
        mapper.writerWithDefaultPrettyPrinter().writeValue(
                project.projectFile().toFile(), olderCurrent);
        final BatchProjectSession withoutDraftField =
                new BatchProjectLoader().load(project.projectFile(),
                        List.of(firstImage, secondImage));
        assertTrue(withoutDraftField.markerDrafts().isEmpty(),
                "A v3 project written before this optional field defaults to no drafts");
    }

    @Test
    void wrongSourceOrMalformedUnfinishedDraftIsRejectedWithoutChangingProjectFile()
            throws Exception {
        final ImagePlus image = new ImagePlus("draft-source.tif",
                new ByteProcessor(20, 18));
        final BatchSourceContext source = new BatchInputFactory()
                .wholeSlideSource(image);
        final BatchProjectSession project = new BatchProjectSession(
                "draft validation", temporaryDirectory.resolve("draft-validation"),
                List.of(), List.of(source));
        final ObjectMapper mapper = new ObjectMapper();
        final ObjectNode wrongSource = (ObjectNode) mapper.readTree(
                project.projectFile().toFile());
        final ObjectNode wrongSourceDrafts = wrongSource.putObject("markerDrafts");
        final ObjectNode foreignDraft = wrongSourceDrafts.putObject("source-other");
        foreignDraft.put("sourceId", "source-other");
        foreignDraft.put("mode", "POLYGON");
        foreignDraft.putArray("points").addObject().put("x", 3).put("y", 4);
        mapper.writerWithDefaultPrettyPrinter().writeValue(
                project.projectFile().toFile(), wrongSource);
        byte[] original = java.nio.file.Files.readAllBytes(project.projectFile());

        assertThrows(IllegalArgumentException.class,
                () -> new BatchProjectLoader().load(project.projectFile(),
                        List.of(image)));
        assertArrayEquals(original,
                java.nio.file.Files.readAllBytes(project.projectFile()));

        final ObjectNode outsideSource = (ObjectNode) mapper.readTree(
                project.projectFile().toFile());
        final ObjectNode invalidDrafts = outsideSource.putObject("markerDrafts");
        final ObjectNode outsideDraft = invalidDrafts.putObject(source.id());
        outsideDraft.put("sourceId", source.id());
        outsideDraft.put("mode", "RECTANGLE");
        outsideDraft.putArray("points").addObject()
                .put("x", 2).put("y", 3);
        outsideDraft.withArray("points").addObject()
                .put("x", 21).put("y", 10);
        mapper.writerWithDefaultPrettyPrinter().writeValue(
                project.projectFile().toFile(), outsideSource);
        original = java.nio.file.Files.readAllBytes(project.projectFile());
        final byte[] malformedDocument = original;

        assertThrows(IllegalArgumentException.class,
                () -> new BatchProjectLoader().load(project.projectFile(),
                        List.of(image)));
        assertArrayEquals(malformedDocument,
                java.nio.file.Files.readAllBytes(project.projectFile()));
        assertFalse(project.markerDrafts().containsKey(source.id()),
                "Invalid file content is never installed into the live session");
    }
}
