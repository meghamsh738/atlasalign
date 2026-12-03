package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;

/** Creates a separate, exact-pixel training input and a channel/axis guide. */
public final class DetectionTrainingHandoff {
    public record Prepared(Path directory, Path input, Path manifest, Path instructions,
            SourcePixelReader.Bounds bounds, long bytes) { }
    private static final long MAX_BYTES = 512L * 1024 * 1024;

    private DetectionTrainingHandoff() { }

    public static Prepared prepare(AnalysisJob job, SourcePixelReader source, Path parent,
            BooleanSupplier cancelled) throws IOException {
        if (!Files.isDirectory(parent) || !Files.isWritable(parent)) throw new IOException("Choose a writable training-copy folder");
        if (!job.source().equals(source.snapshot())) throw new IOException("Source pixels or metadata changed before the training copy was prepared");
        final SourcePixelReader.Bounds bounds = job.regions().isEmpty()
                ? new SourcePixelReader.Bounds(0, 0, job.source().metadata().width(), job.source().metadata().height())
                : AnalysisService.bounds(job);
        final long bytes = Math.multiplyExact(Math.multiplyExact((long) bounds.pixelCount(), job.selection().slices()),
                Math.multiplyExact((long) job.selection().channels().size(), job.source().metadata().bitDepth() / 8));
        if (bytes > MAX_BYTES) throw new IOException("Training copy would exceed 512 MiB. Select a smaller analysis ROI or Z range; source data was not changed.");
        NumericNpy.check(cancelled);
        final String folderName = "ilastik-training-" + safe(job.sectionId()) + "-" + UUID.randomUUID().toString().substring(0, 8);
        final Path directory = parent.toAbsolutePath().resolve(folderName);
        Files.createDirectory(directory); // unique, owned output; no prior training folder is replaced
        boolean complete = false;
        try {
            final Path input = directory.resolve("training-input.npy");
            NumericNpy.writeSource(input, job, source, bounds, cancelled);
            if (!job.source().equals(source.snapshot())) throw new IOException("Source pixels or metadata changed while the training copy was being prepared");
            final Path manifest = directory.resolve("training-manifest.json");
            final List<ChannelEntry> channels = java.util.stream.IntStream.range(0, job.selection().channels().size())
                    .mapToObj(i -> new ChannelEntry(i, job.selection().channels().get(i).sourceChannel(), job.selection().channels().get(i).marker())).toList();
            final String axes = job.selection().mode() == AnalysisSelection.Mode.STACK_3D ? "zyxc" : "yxc";
            final var record = new Manifest("atlasalign-ilastik-training-input-v1", job.jobId(), job.animalId(), job.sectionId(),
                    job.sourceTitle(), job.source(), job.sourceContext(), job.selection(), bounds, axes,
                    job.source().metadata().bitDepth(), channels, job.source().metadata().calibration(), AnalysisFiles.sha256(input));
            AnalysisFiles.save(manifest, "atlasalign-training-input-envelope-v1", record);
            final Path instructions = directory.resolve("README.txt");
            Files.writeString(instructions, instructions(job, axes, channels, input), StandardOpenOption.CREATE_NEW);
            complete = true;
            return new Prepared(directory, input, manifest, instructions, bounds, Files.size(input));
        } finally {
            if (!complete) AnalysisFiles.deleteOwnedTemporary(directory);
        }
    }

    /** Launches the installed desktop app. A positional image argument is not a GUI input API. */
    public static Process launchIlastik(String executable) throws IOException {
        final Path program = Path.of(executable);
        if (!Files.isRegularFile(program) || !Files.isExecutable(program))
            throw new IOException("Choose the installed ilastik executable before launching the training app");
        return new ProcessBuilder(List.of(program.toString()))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private record ChannelEntry(int arrayChannel, int sourceChannel, String marker) { }
    private record Manifest(String schema, String jobId, String animalId, String sectionId, String sourceTitle,
            org.atlasalign.core.SourceImageSnapshot source, AnalysisJob.SourceContext sourceContext,
            AnalysisSelection selection, SourcePixelReader.Bounds bounds, String axes, int bitDepth,
            List<ChannelEntry> channels, org.atlasalign.core.CalibrationMetadata calibration, String inputSha256) { }

    private static String instructions(AnalysisJob job, String axes, List<ChannelEntry> channels, Path input) {
        final var map = new StringBuilder();
        for (final ChannelEntry c : channels) map.append("  NPY channel ").append(c.arrayChannel() + 1)
                .append(" → source channel C").append(c.sourceChannel()).append(" · ").append(c.marker()).append('\n');
        final String workflow = job.selection().mode() == AnalysisSelection.Mode.STACK_3D
                ? "The input is a true selected Z stack. Set its axes to ZYXC (" + axes + ") in ilastik."
                : "The input is one 2D plane. Set its axes to YXC (" + axes + ") in ilastik.";
        return "AtlasAlign → ilastik training handoff\n\n"
                + "Prepared from an exact copy of the selected opened-source pixels. No source pixels were normalized, rescaled, projected, or overwritten.\n"
                + "Axes: " + axes + " (C-order)\n" + workflow + "\n"
                + "Source Z: " + job.selection().firstSlice() + "–" + job.selection().lastSlice()
                + " · source T: " + job.selection().frame() + "\n"
                + "Source crop offset: X=" + (job.regions().isEmpty() ? 0 : AnalysisService.bounds(job).minimumX())
                + ", Y=" + (job.regions().isEmpty() ? 0 : AnalysisService.bounds(job).minimumY()) + "\n"
                + "Channel map (preserve this order):\n" + map + "\n"
                + "Training steps\n"
                + "1. In ilastik, create a Pixel Classification project. In Data Selection, add this prepared image file:\n"
                + input.toAbsolutePath() + "\n"
                + "   AtlasAlign launches ilastik without an image argument; select the file above in the GUI. Confirm its axis meaning and channel order from this file and training-manifest.json.\n"
                + "2. Annotate representative cells and background from this acquisition. Keep training channels, dimensions, pixel scale, bit depth, and preprocessing compatible with prediction inputs. Save the .ilp project.\n"
                + "3. For individual cell counts, make a separate Object Classification project from prediction maps and provide a segmentation that gives every cell a unique label. Train cell categories there. In the GUI, configure the object-table CSV export once before saving the project.\n"
                + "4. Return to AtlasAlign and select the saved .ilp file. Category filtering requires that saved table-export configuration. Models without a configured table remain available for manual object review only.\n\n"
                + "Object identities are instance labels; predicted categories are separate labels. Class probabilities are raw model outputs and are not calibrated confidence. Review all boundary and unknown objects.\n"
                + "No ilastik runtime, model weights, Python package, or service is bundled by AtlasAlign.\n\n"
                + "Official ilastik documentation (ilastik developers):\n"
                + "Headless operation: https://www.ilastik.org/documentation/basics/headless\n"
                + "Object Classification: https://www.ilastik.org/documentation/objects/objects\n";
    }

    private static String safe(String text) {
        final String safe = text.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return safe.isBlank() ? "section" : safe.substring(0, Math.min(40, safe.length()));
    }
}
