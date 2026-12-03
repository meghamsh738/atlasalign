package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.core.CalibrationMetadata;

/** A deliberately acquisition-specific recipe, not a claim of biological accuracy. */
public record DetectionPreset(String schema, String name, String executable,
        Model pixelModel, Model objectModel, AnalysisSelection.Mode mode,
        List<AnalysisSelection.Channel> channels, CalibrationMetadata calibration, int bitDepth,
        int positiveClass, double probabilityThreshold, int threads, int memoryMb,
        int timeoutSeconds, int maximumInputMiB, String acquisitionNotes, boolean classFilteringEnabled) {
    public static final String SCHEMA = "atlasalign-detection-preset-v1";

    /** Compatibility constructor for presets and callers created before class-table filtering. */
    public DetectionPreset(String schema, String name, String executable, Model pixelModel, Model objectModel,
            AnalysisSelection.Mode mode, List<AnalysisSelection.Channel> channels, CalibrationMetadata calibration,
            int bitDepth, int positiveClass, double probabilityThreshold, int threads, int memoryMb,
            int timeoutSeconds, int maximumInputMiB, String acquisitionNotes) {
        this(schema, name, executable, pixelModel, objectModel, mode, channels, calibration, bitDepth,
                positiveClass, probabilityThreshold, threads, memoryMb, timeoutSeconds, maximumInputMiB,
                acquisitionNotes, false);
    }
    public record Model(String path, String sha256) {
        public Model {
            if (Objects.requireNonNull(path).isBlank() || !Objects.requireNonNull(sha256).matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Choose a saved ilastik model");
        }
        public static Model capture(Path path) throws IOException {
            if (!Files.isRegularFile(path) || !path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".ilp"))
                throw new IOException("Choose an existing .ilp project");
            return new Model(path.toAbsolutePath().toString(), AnalysisFiles.sha256(path));
        }
        public void verify() throws IOException {
            if (!Files.isRegularFile(Path.of(path)) || !sha256.equals(AnalysisFiles.sha256(Path.of(path))))
                throw new IOException("The model is missing or changed. Save a new preset after reviewing it: " + path);
        }
    }
    public DetectionPreset {
        if (!SCHEMA.equals(schema)) throw new IllegalArgumentException("Unsupported detection preset");
        if (Objects.requireNonNull(name).isBlank() || Objects.requireNonNull(executable).isBlank())
            throw new IllegalArgumentException("Name the preset and choose the ilastik executable");
        Objects.requireNonNull(pixelModel); Objects.requireNonNull(mode); Objects.requireNonNull(calibration);
        if (classFilteringEnabled && objectModel == null)
            throw new IllegalArgumentException("Category filtering requires an Object Classification model with a configured class table");
        channels = List.copyOf(channels);
        if (channels.isEmpty() || (bitDepth != 8 && bitDepth != 16 && bitDepth != 32)
                || positiveClass < 1 || positiveClass > 32 || !Double.isFinite(probabilityThreshold)
                || probabilityThreshold <= 0 || probabilityThreshold > 1
                || threads < 1 || threads > 64 || memoryMb < 512 || memoryMb > 131072
                || timeoutSeconds < 1 || timeoutSeconds > 86400 || maximumInputMiB < 1 || maximumInputMiB > 512)
            throw new IllegalArgumentException("Invalid detection settings");
        if (Objects.requireNonNull(acquisitionNotes).isBlank())
            throw new IllegalArgumentException("Record the marker, acquisition scale and training recipe before saving a preset");
    }
    public void verify(final AnalysisJob job) throws IOException {
        if (!Files.isRegularFile(Path.of(executable)) || !Files.isExecutable(Path.of(executable)))
            throw new IOException("Choose the installed ilastik executable (on macOS: Contents/MacOS/ilastik)");
        verifyInputCompatibility(job);
        pixelModel.verify(); IlastikModelChecks.requireWorkflow(Path.of(pixelModel.path()), false);
        if (objectModel != null) {
            objectModel.verify(); IlastikModelChecks.requireWorkflow(Path.of(objectModel.path()), true);
            if (classFilteringEnabled) IlastikModelChecks.requireConfiguredTableExport(Path.of(objectModel.path()));
        }
    }

    /** Checks captured input compatibility without requiring an installed executable or model files. */
    void verifyInputCompatibility(final AnalysisJob job) throws IOException {
        if (job.selection().mode() != mode || !job.selection().channels().equals(channels)
                || job.source().metadata().bitDepth() != bitDepth)
            throw new IOException("Preset input type, channel order/names or pixel type differs. Choose a matching preset.");
        final var actual = job.source().metadata().calibration();
        if (!actual.canonicalSpatialUnit().equals(calibration.canonicalSpatialUnit())
                || !same(actual.pixelWidth(), calibration.pixelWidth()) || !same(actual.pixelHeight(), calibration.pixelHeight())
                || (mode == AnalysisSelection.Mode.STACK_3D && !same(actual.pixelDepth(), calibration.pixelDepth())))
            throw new IOException("Acquisition scale differs from this preset. Retrain or explicitly create a compatible preset; source pixels are never rescaled.");
    }
    private static boolean same(double a, double b) {
        return Double.compare(a, b) == 0 || Double.isFinite(a) && Double.isFinite(b)
                && Math.abs(a - b) <= 1e-6 * Math.max(Math.abs(a), Math.abs(b));
    }
}
