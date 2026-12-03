package org.atlasalign.plugin.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ByteProcessor;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.SlideSectionSuggester;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.Point2D;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BatchProjectSessionTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void queueOrderSettingsAndStatusAreAutosaved() throws Exception {
        final ImagePlus source = new ImagePlus("slide.tif",
                new ByteProcessor(20, 20));
        final var snapshot = new ImagePlusSourceImage(source).snapshot();
        final BatchProjectSession project = new BatchProjectSession(
                "test batch", temporaryDirectory.resolve("project"),
                List.of(item(source, snapshot, "one", "Section 1", 250),
                        item(source, snapshot, "two", "Section 2", 251)));

        project.renameSelected("Anterior");
        project.setSelectedCoronalLevel(245);
        project.setStatus("one", BatchReviewStatus.REVIEW_OPEN,
                "Window opened");
        project.moveSelected(1);

        assertEquals("two", project.items().get(0).section().id());
        assertEquals("Anterior", project.items().get(1).section().name());
        final var json = new ObjectMapper().readTree(
                project.projectFile().toFile());
        assertEquals("batch-project-v3.json", project.projectFile().getFileName().toString());
        assertEquals("atlasalign-review-batch-v3",
                json.path("schema").asText());
        assertEquals("two", json.path("sections").get(0)
                .path("id").asText());
        assertEquals("Anterior", json.path("sections").get(1)
                .path("name").asText());
        assertEquals(245, json.path("sections").get(1)
                .path("initialCoronalLevel").asInt());
        assertEquals("REVIEW_OPEN", json.path("sections").get(1)
                .path("status").asText());
        assertTrue(project.nextPendingIndex().isPresent());
    }

    @Test
    void wholeSlideMayStartWithoutAcceptedSectionsAndKeepsAcceptedMarkersOnSuggestionRerun() throws Exception {
        final ImagePlus source = new ImagePlus("whole-slide.tif",
                new ByteProcessor(100, 80));
        final BatchSourceContext context = new BatchInputFactory()
                .wholeSlideSource(source);
        final var directory = temporaryDirectory.resolve("empty-slide");
        final BatchProjectSession project = new BatchProjectSession(
                "whole slide", directory, List.of(), List.of(context));

        assertTrue(project.items().isEmpty());
        var document = new ObjectMapper().readTree(project.projectFile().toFile());
        assertEquals(BatchProjectSession.SCHEMA, document.path("schema").asText());
        assertEquals(1, document.path("sourceRecords").size());
        assertEquals(0, document.path("sections").size());

        final int[] preview = new int[10 * 8];
        java.util.Arrays.fill(preview, 245);
        for (int y = 2; y < 6; y++) {
            java.util.Arrays.fill(preview, y * 10 + 1, y * 10 + 5, 15);
        }
        final var result = new SlideSectionSuggester().suggest(preview,
                10, 8, 100, 80,
                new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.DARK_FOREGROUND, 1));
        project.replaceAutomaticSuggestions(context.id(), result,
                context.verifiedSource().pixelSha256());
        final String firstProposalId = project.proposals().get(0).id();
        final SlideSectionProposal manual = project.addManualProposal(
                context.id(), "Manual review marker",
                List.of(new Point2D(60, 10), new Point2D(80, 10),
                        new Point2D(80, 30), new Point2D(60, 30)), null);
        final BatchReviewItem accepted = project.acceptProposal(
                firstProposalId, 264);

        project.replaceAutomaticSuggestions(context.id(), result,
                context.verifiedSource().pixelSha256());

        assertEquals(1, project.items().size());
        assertEquals(accepted.section().id(), project.items().get(0).section().id());
        assertTrue(project.proposals().stream().anyMatch(proposal ->
                proposal.id().equals(manual.id())));
        assertEquals(1, project.proposals().stream().filter(proposal ->
                proposal.origin() == SlideSectionProposal.Origin.AUTOMATIC).count());
        assertFalse(project.proposals().stream().anyMatch(proposal ->
                proposal.id().equals(firstProposalId)));

        final BatchProjectSession restored = new BatchProjectLoader().load(
                project.projectFile(), List.of(source));
        assertEquals(1, restored.items().size());
        assertTrue(restored.proposals().stream().anyMatch(proposal ->
                proposal.id().equals(manual.id())));
        assertTrue(restored.proposals().stream().anyMatch(proposal ->
                proposal.origin() == SlideSectionProposal.Origin.AUTOMATIC));
    }

    @Test
    void replacementMarkerCreatesFreshQueueEntryAndRetainsOriginalCheckpoint() throws Exception {
        final ImagePlus source = new ImagePlus("slide.tif",
                new ByteProcessor(100, 80));
        final var snapshot = new ImagePlusSourceImage(source).snapshot();
        final BatchReviewPreset preset = new BatchReviewPreset("DG review",
                new RegistrationInput(1, 1, 1), List.of(1),
                List.of(new BatchRegionTarget(726, "DG", "Dentate gyrus", true)));
        final BatchSectionReviewSettings settings = new BatchSectionReviewSettings(
                preset.registrationInput(), preset.exportSelection(),
                preset.regionTargets(), preset.name(), "", null);
        final BatchReviewItem original = item(source, snapshot,
                "original", "Section A", 250).withReviewSettings(settings);
        final BatchSectionProgress reviewed = new BatchSectionProgress(7,
                false, -1, "", 0, 0, null,
                "sections/original/review.atlasalign.json",
                BatchSectionProgress.SaveState.SAVED, null);
        final var projectDirectory = temporaryDirectory.resolve("replace");
        final BatchProjectSession project = new BatchProjectSession("slide",
                projectDirectory, List.of(original.withProgress(reviewed)));
        final Path checkpoint = project.defaultCheckpoint(original.section());
        java.nio.file.Files.createDirectories(checkpoint.getParent());
        final byte[] savedCheckpoint = "original checkpoint bytes".getBytes(
                java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.write(checkpoint, savedCheckpoint);

        final BatchReviewItem replacement = project.addMarkerFromSection(
                "original", "Section A replacement",
                List.of(new Point2D(30, 20), new Point2D(60, 20),
                        new Point2D(60, 50), new Point2D(30, 50)),
                250, "original");

        assertEquals(2, project.items().size());
        assertEquals(reviewed, project.items().get(0).progress());
        assertArrayEquals(savedCheckpoint,
                java.nio.file.Files.readAllBytes(checkpoint));
        assertNotEquals("original", replacement.section().id());
        assertEquals(30, replacement.section().minimumX());
        assertEquals(20, replacement.section().minimumY());
        assertEquals(30, replacement.section().width());
        assertEquals(30, replacement.section().height());
        assertEquals("original", replacement.reviewSettings()
                .replacementOfSectionId());
        assertEquals(settings.registrationInput(),
                replacement.reviewSettings().registrationInput());
        assertEquals(settings.exportSelection(),
                replacement.reviewSettings().exportSelection());
        assertEquals(settings.regionTargets(),
                replacement.reviewSettings().regionTargets());
        assertEquals(BatchReviewStatus.PENDING, replacement.section().status());
        assertEquals(BatchSectionProgress.initial(), replacement.progress());
        assertNotNull(project.checkpoint(project.items().get(0)).orElse(null));
        assertTrue(project.checkpoint(replacement).isEmpty());
    }

    @Test
    void presetSharesCompatibleScopeAndPersistsAnExplicitZException() throws Exception {
        final ImagePlus compatible = multidimensional("compatible.tif", 2, 2, 1);
        final ImagePlus incompatible = multidimensional("short-z.tif", 2, 1, 1);
        final var items = new BatchInputFactory().openImages(
                List.of(compatible, incompatible), 264, 0);
        final BatchProjectSession project = new BatchProjectSession("presets",
                temporaryDirectory.resolve("presets"), items);
        final BatchReviewPreset preset = new BatchReviewPreset("DG review",
                new RegistrationInput(1, 2, 1), List.of(1, 2),
                List.of(new BatchRegionTarget(726, "DG", "Dentate gyrus", true)));
        project.savePreset(preset);

        final var applied = project.applyPresetToSections("DG review",
                Set.of(items.get(0).section().id(), items.get(1).section().id()), Set.of());

        assertEquals(List.of(items.get(0).section().id()), applied.appliedSectionIds());
        assertEquals(List.of(items.get(1).section().id()),
                List.copyOf(applied.exceptions().keySet()));
        assertTrue(applied.exceptions().get(items.get(1).section().id())
                .contains("outside the source image"));
        assertEquals(new RegistrationInput(1, 2, 1),
                project.items().get(0).reviewSettings().registrationInput());
        assertEquals(new ExportSelection(List.of(1, 2), 2, 1),
                project.items().get(0).reviewSettings().exportSelection());
        assertEquals("DG", project.items().get(0).reviewSettings()
                .regionTargets().get(0).acronym());
        assertTrue(project.items().get(1).reviewSettings().exceptionReason()
                .contains("outside the source image"));

        final BatchProjectSession reloaded = new BatchProjectLoader().load(
                project.projectFile(), List.of(compatible, incompatible));
        assertEquals("DG review", reloaded.presets().get(0).name());
        assertEquals("DG", reloaded.items().get(0).reviewSettings()
                .regionTargets().get(0).acronym());
        assertTrue(reloaded.items().get(1).reviewSettings().exceptionReason()
                .contains("outside the source image"));
    }

    @Test
    void presetDoesNotReplaceExistingReviewSettings() {
        final ImagePlus source = new ImagePlus("protected.tif",
                new ByteProcessor(20, 20));
        final var items = new BatchInputFactory().openImages(List.of(source), 264, 0);
        final BatchProjectSession project = new BatchProjectSession("protected",
                temporaryDirectory.resolve("protected"), items);
        project.savePreset(new BatchReviewPreset("scope",
                new RegistrationInput(1, 1, 1), List.of(1), List.of()));
        project.setStatus(items.get(0).section().id(),
                BatchReviewStatus.REVIEW_OPEN, "Existing review is open");

        final var result = project.applyPresetToSections("scope",
                Set.of(items.get(0).section().id()), Set.of());

        assertTrue(result.appliedSectionIds().isEmpty());
        assertTrue(result.exceptions().get(items.get(0).section().id())
                .contains("non-pending section state"));
        assertNull(project.items().get(0).reviewSettings().registrationInput());
    }

    private static ImagePlus multidimensional(
            final String title,
            final int channels,
            final int slices,
            final int frames) {
        final ImageStack stack = new ImageStack(20, 20);
        for (int plane = 0; plane < channels * slices * frames; plane++) {
            stack.addSlice("plane " + plane, new ByteProcessor(20, 20));
        }
        final ImagePlus image = new ImagePlus(title, stack);
        image.setDimensions(channels, slices, frames);
        return image;
    }

    private static BatchReviewItem item(
            final ImagePlus source,
            final org.atlasalign.core.SourceImageSnapshot snapshot,
            final String id,
            final String name,
            final int level) {
        final BatchSection section = new BatchSection(id, name,
                source.getTitle(), snapshot.pixelSha256(),
                source.getWidth(), source.getHeight(),
                0, 0, source.getWidth(), source.getHeight(),
                List.of(new Point2D(0, 0), new Point2D(source.getWidth(), 0),
                        new Point2D(source.getWidth(), source.getHeight()),
                        new Point2D(0, source.getHeight())),
                level, BatchReviewStatus.PENDING, "");
        return new BatchReviewItem(source, snapshot, section);
    }
}
