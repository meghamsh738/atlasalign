package org.atlasalign.plugin.batch;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.plugin.RegionalCountAlignment;
import org.atlasalign.plugin.analysis.AnalysisFiles;
import org.atlasalign.plugin.analysis.AnalysisJob;
import org.atlasalign.plugin.analysis.DetectionPreset;
import org.atlasalign.plugin.analysis.RegionalCountJob;
import org.atlasalign.plugin.analysis.RegionalCountService;
import org.atlasalign.plugin.project.ReviewProjectContext;
import org.atlasalign.plugin.project.ReviewProjectStore;
import org.atlasalign.plugin.source.BioFormatsNativeCropReader;

/** Connects one selected slide marker with its independent, editable regional measurement. */
final class BatchRegionalCounts {
    final BatchProjectSession project;
    final BatchLaunchSettings settings;
    final DetectionPreset preset;

    BatchRegionalCounts(BatchProjectSession project, BatchLaunchSettings settings, DetectionPreset preset) {
        this.project = project;
        this.settings = settings;
        this.preset = preset;
    }

    record Request(BatchReviewItem item, RegistrationInput input) {}
    record Prepared(Request request, Path directory, String key, String warning) {}

    // One writer per saved regional review, including other Fiji processes.
    static FileChannel lock(Path directory) throws IOException {
        FileChannel channel = FileChannel.open(directory.resolve(".review.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (channel.tryLock() != null) return channel;
        } catch (OverlappingFileLockException alreadyOpen) {
            // A different window in this JVM owns the same section.
        } catch (IOException failure) { channel.close(); throw failure; }
        channel.close();
        throw new IOException("This section already has an open count review.");
    }

    Request select(BatchReviewItem item) {
        var input = item.reviewSettings().registrationInput();
        if (input == null) {
            var parent = project.sources().stream().filter(source -> source.source() == item.source())
                    .findFirst().orElseThrow();
            input = new RegistrationInput(project.suggestionRules(parent.id()).channel(),
                    item.source().getZ(), item.source().getT());
        }
        return new Request(item, input);
    }

    boolean current(Request request) {
        var item = request.item();
        var latest = project.items().stream().filter(i -> i.section().id().equals(item.section().id()))
                .findFirst().orElse(null);
        if (latest == null || !latest.verifiedSource().equals(item.verifiedSource())) return false;
        var a = item.section();
        var b = latest.section();
        var state = latest.progress().saveState();
        return a.markerVertices().equals(b.markerVertices()) && a.initialCoronalLevel() == b.initialCoronalLevel()
                && a.name().equals(b.name()) && item.reviewSettings().equals(latest.reviewSettings())
                && item.progress().alignmentRevision() == latest.progress().alignmentRevision()
                && item.progress().accepted() == latest.progress().accepted()
                && project.checkpoint(item).equals(project.checkpoint(latest))
                && state != BatchSectionProgress.SaveState.DIRTY && state != BatchSectionProgress.SaveState.FAILED;
    }

    Prepared prepare(Request request, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        var item = request.item();
        var section = item.section();
        if (!current(request)) throw new IOException("Save the section alignment and reopen the count queue.");
        var store = new ReviewProjectStore();
        var checkpointPath = project.checkpoint(item);
        byte[] checkpoint = checkpointPath.isPresent() ? store.read(checkpointPath.get()) : null;
        if (checkpoint == null && item.progress().alignmentRevision() >= 0)
            throw new IOException("Save the current alignment before counting this section.");
        var input = checkpoint == null ? request.input() : store.header(checkpoint).registrationInput();
        var selection = new AnalysisSelection(preset.mode(), preset.channels(), input.slice(), input.slice(), input.frame());
        String path = ReviewProjectContext.sourcePath(item.source()).orElseThrow(
                () -> new IOException("Open the original microscope file before counting this section."));
        // A different input owns its own directory so prior reviewer edits stay recoverable.
        String key = digest(AnalysisFiles.JSON.writeValueAsBytes(List.of("hip-count-v1",
                item.verifiedSource().pixelSha256(), path, section.id(), section.name(), section.markerVertices(),
                section.initialCoronalLevel(), input, selection, preset, checkpoint == null ? "" : digest(checkpoint),
                settings.useLocalDeepSlice(), settings.maximumPreviewDimension(),
                org.atlasalign.plugin.ReviewAlignmentCommand.provenance(new org.atlasalign.atlas.AtlasRepository()
                    .openAllenMouse25um(settings.atlasCacheDirectory().toPath())).identitySha256())));
        Path directory = project.defaultCheckpoint(section).getParent().resolve("regional-counts").resolve(key);
        Files.createDirectories(directory);
        String warning = "";
        progress.accept("Reading original microscope pixels");
        try (var lock = lock(directory); var reader = BioFormatsNativeCropReader.open(item)) {
            var nativePixels = reader.sectionReader();
            var mapping = reader.mapping();
            selection.validateAgainst(nativePixels.snapshot().metadata());
            RegionalCountJob job;
            var service = new RegionalCountService();
            if (Files.exists(directory.resolve(RegionalCountJob.FILE_NAME))) {
                job = service.reopen(directory, key, nativePixels, mapping);
            } else {
                var crop = new SectionImageExtractor().extract(item);
                try {
                    if (checkpoint != null) BatchReviewCheckpoint.requireSection(store.header(checkpoint), item, crop);
                    try (var alignment = RegionalCountAlignment.prepare(crop, input, section.initialCoronalLevel(),
                            settings, checkpoint, cancelled, progress)) {
                        var context = new AnalysisJob.SourceContext(path, Integer.toString(mapping.seriesIndex()),
                                Integer.toString(mapping.reviewedResolutionIndex()), section.sourceName(),
                                section.sourcePixelSha256(), section.minimumX(), section.minimumY());
                        job = service.openOrCapture(directory, key, alignment, nativePixels, mapping,
                                "", section.id(), section.name(), context, selection, preset);
                    }
                } finally { crop.flush(); }
            }
            if (cancelled.getAsBoolean()) throw new IOException("Cancelled before cell detection.");
            if (job.currentRunId().isEmpty()) {
                progress.accept("Detecting Iba1 cell bodies");
                try {
                    job.runDetection(directory, cancelled, (label, fraction) -> progress.accept(label));
                    job.save(directory);
                } catch (IOException failure) {
                    if (cancelled.getAsBoolean()) throw failure;
                    warning = "Outline ready. " + failure.getMessage();
                }
            }
        }
        if (!current(request)) throw new IOException("The alignment was edited. Prepare this section again.");
        return new Prepared(request, directory, key, warning);
    }

    static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
