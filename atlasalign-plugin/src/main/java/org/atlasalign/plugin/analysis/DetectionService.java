package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import org.atlasalign.application.analysis.*;
import org.atlasalign.application.export.SourcePixelReader;

/** Immutable prediction artifacts. Review and regional measurement are separate operations. */
public final class DetectionService {
    /** `time` is ilastik's zero-based table time index, independent of source Z and source T. */
    public record Instance(long id, int time, long samples, double x, double y, double z, boolean touchesCropBoundary) {
        public Instance(long id, long samples, double x, double y, double z, boolean touchesCropBoundary) {
            this(id, 0, samples, x, y, z, touchesCropBoundary);
        }
    }
    public record Signal(String roiId, String name, String side, long positiveSamples, long validSamples,
            Double positiveFraction, Double positiveAreaMm2, Double positiveVolumeMm3) { }
    public record Record(String schema, AnalysisJob job, DetectionPreset preset, SourcePixelReader.Bounds bounds,
            boolean previewOnly, List<Instance> instances, List<DetectionClassTable.Prediction> classPredictions, List<Signal> signals,
            Map<String, Double> seconds, Map<String, String> artifacts, List<String> warnings) {
        public Record {
            if (!"atlasalign-detection-v1".equals(schema)) throw new IllegalArgumentException("Unsupported detection result");
            Objects.requireNonNull(job); Objects.requireNonNull(preset); Objects.requireNonNull(bounds);
            instances = List.copyOf(instances); classPredictions = classPredictions == null ? List.of() : List.copyOf(classPredictions); signals = List.copyOf(signals);
            seconds = Map.copyOf(seconds); artifacts = Map.copyOf(artifacts); warnings = List.copyOf(warnings);
        }
        public Record(String schema, AnalysisJob job, DetectionPreset preset, SourcePixelReader.Bounds bounds,
                boolean previewOnly, List<Instance> instances, List<Signal> signals,
                Map<String, Double> seconds, Map<String, String> artifacts, List<String> warnings) {
            this(schema, job, preset, bounds, previewOnly, instances, List.of(), signals, seconds, artifacts, warnings);
        }
    }
    public record Result(Path directory, Record record) { }
    private final SourcePixelReader source;
    private final LocalIlastik.Runner runner;
    public DetectionService(SourcePixelReader source) { this(source, LocalIlastik::run); }
    public DetectionService(SourcePixelReader source, LocalIlastik.Runner runner) { this.source = source; this.runner = runner; }

    public Result run(AnalysisJob job, DetectionPreset preset, Path folder, boolean preview,
            BooleanSupplier cancel, BiConsumer<String, Double> progress) throws IOException {
        return run(job, preset, folder, preview, null, cancel, progress);
    }

    public Result run(AnalysisJob job, DetectionPreset preset, Path folder, boolean preview,
            SourcePixelReader.Bounds previewArea, BooleanSupplier cancel, BiConsumer<String, Double> progress) throws IOException {
        if (!Files.isDirectory(folder) || !Files.isWritable(folder)) throw new IOException("Choose a writable results folder");
        if (!preview && job.regions().isEmpty()) throw new IOException("Select a finished ROI, or use Preview field first");
        final var bounds = predictionBounds(job, preview, previewArea);
        preset.verify(job); NumericNpy.check(cancel);
        final Path target = folder.toAbsolutePath().resolve("detection-" + job.jobId());
        if (Files.exists(target)) throw new IOException("This detection job already exists. Start a new run.");
        final int planes = job.selection().lastSlice() - job.selection().firstSlice() + 1;
        final long samples = Math.multiplyExact((long) bounds.pixelCount(), planes);
        final long inputBytes = Math.multiplyExact(samples, job.selection().channels().size() * (long) (job.source().metadata().bitDepth() / 8));
        // The whole-volume object workflow must fit. No silent downsampling or per-tile identity duplication.
        if (inputBytes > preset.maximumInputMiB() * 1024L * 1024 || samples * 128 > preset.memoryMb() * 1024L * 1024)
            throw new IOException("This field exceeds the preset's memory budget. Preview a small field or create a smaller analysis ROI; no image was rescaled.");
        final Path pending = Files.createTempDirectory(folder.toAbsolutePath(), ".detection-pending-");
        boolean published = false;
        final Map<String, Double> times = new LinkedHashMap<>();
        try {
            long start = System.nanoTime(); progress.accept("Checking source", .01); requireSource(job);
            times.put("sourceVerificationBefore", elapsed(start));
            start = System.nanoTime(); progress.accept("Copying exact input", .05);
            NumericNpy.writeSource(pending.resolve("input.npy"), job, source, bounds, cancel);
            times.put("loadingAndExchange", elapsed(start));
            copyModel(preset.pixelModel(), pending.resolve("pixel.ilp"));
            start = System.nanoTime(); progress.accept("ilastik pixel prediction", .20);
            runner.run(LocalIlastik.command(preset, pending.resolve("pixel.ilp"), pending.resolve("input.npy"), null,
                    pending.resolve("probabilities.npy")), preset, pending.resolve("pixel.log"), cancel);
            times.put("pixelCalculation", elapsed(start));
            final var probabilities = NumericNpy.read(pending.resolve("probabilities.npy"), 1024L * 1024 * 1024);
            validateShape(probabilities, bounds, planes, preset.mode(), false);
            final int classes = probabilities.shape()[probabilities.shape().length - 1];
            if (classes < 2 || classes > 32 || preset.positiveClass() > classes || !probabilities.dtype().substring(1).startsWith("f"))
                throw new IOException("Expected at least two pixel-probability classes. Choose Pixel Classification, not Cell Density Counting.");
            final List<Instance> instances;
            List<DetectionClassTable.Prediction> classPredictions;
            String classTableWarning = null;
            if (preset.objectModel() != null) {
                copyModel(preset.objectModel(), pending.resolve("objects.ilp"));
                start = System.nanoTime(); progress.accept("ilastik object identities", .50);
                runner.run(LocalIlastik.command(preset, pending.resolve("objects.ilp"), pending.resolve("input.npy"),
                        pending.resolve("probabilities.npy"), pending.resolve("identities.npy")), preset, pending.resolve("objects.log"), cancel);
                times.put("objectCalculation", elapsed(start));
                final var identities = NumericNpy.read(pending.resolve("identities.npy"), 1024L * 1024 * 1024);
                validateShape(identities, bounds, planes, preset.mode(), true);
                instances = instances(identities, bounds, planes, job.selection().firstSlice(), cancel);
                final Path classTable = pending.resolve("object-features.csv");
                if (Files.isRegularFile(classTable)) {
                    final var parsedClassPredictions = DetectionClassTable.read(classTable);
                    try {
                        DetectionClassTable.requireMatchingObjectIdentities(parsedClassPredictions, instances);
                        classPredictions = parsedClassPredictions;
                    } catch (IOException error) {
                        // Keep the verified pixel and identity prediction usable for manual review, but never
                        // expose labels that cannot be joined to this exact set of (time, objectId) identities.
                        classPredictions = List.of();
                        classTableWarning = error.getMessage();
                    }
                } else {
                    classPredictions = List.of();
                    if (preset.classFilteringEnabled()) throw new IOException("The model did not export its configured object class table. In ilastik, configure CSV table export in the GUI, save the model, and try again.");
                }
            } else { instances = List.of(); classPredictions = List.of(); times.put("objectCalculation", 0.0); }
            start = System.nanoTime(); progress.accept("Mapping predictions to exact ROI masks", .80);
            final List<Signal> signals = signals(job, bounds, probabilities, classes, preset, cancel);
            times.put("predictionMapping", elapsed(start));
            final var warnings = new ArrayList<String>();
            warnings.add("Unreviewed predictions. Inspect overlays, correct objects and confirm the model on held-out annotated images.");
            warnings.add("Object assignment uses the unique instance centroid; each ID is counted once in each containing ROI. Overlapping ROIs are not additive.");
            warnings.add("Positive signal is class " + preset.positiveClass() + " probability ≥ " + preset.probabilityThreshold() + "; it is not a cell count.");
            if (preview) warnings.add("Small preview field only. It cannot supply full-ROI counts or densities.");
            if (preset.objectModel() == null) warnings.add("No object-identity model: object counts are unmeasured, not zero.");
            if (classTableWarning != null) warnings.add(classTableWarning);
            else if (preset.objectModel() != null && classPredictions.isEmpty()) warnings.add("No configured object class table: category filtering is unavailable; review each object manually.");
            if (!classPredictions.isEmpty()) warnings.add("Object IDs are joined to class rows by ilastik time and object identity. Raw class probabilities are stored as model outputs, not calibrated confidence.");
            if (instances.stream().anyMatch(Instance::touchesCropBoundary))
                warnings.add("Objects touching the prediction crop boundary need review. They are initially excluded from accepted counts.");
            if (job.selection().mode() == AnalysisSelection.Mode.STACK_3D)
                warnings.add("2D outlines are extruded through selected Z unless the saved setup contains per-plane refinements.");
            start = System.nanoTime(); progress.accept("Verifying source and models", .93);
            requireSource(job); preset.pixelModel().verify(); if (preset.objectModel() != null) preset.objectModel().verify();
            times.put("sourceVerificationAfter", elapsed(start));
            writeObjectTable(pending.resolve("automated-objects.csv"), instances, classPredictions);
            writeSignals(pending.resolve("marker-signal.csv"), signals);
            new AnalysisJobStore().save(pending.resolve("job.atlasalign-analysis.json"), job);
            final Map<String, String> hashes = new TreeMap<>();
            try (var paths = Files.list(pending)) {
                for (final var p : paths.filter(Files::isRegularFile).toList()) { NumericNpy.check(cancel); hashes.put(p.getFileName().toString(), AnalysisFiles.sha256(p)); }
            }
            final var record = new Record("atlasalign-detection-v1", job, preset, bounds, preview, instances, classPredictions, signals, times, hashes, warnings);
            AnalysisFiles.save(pending.resolve("detection.json"), "atlasalign-detection-envelope-v1", record);
            NumericNpy.check(cancel); Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE); published = true;
            progress.accept("Prediction saved · review required", 1.0); return new Result(target, record);
        } catch (IOException | RuntimeException error) {
            // Retain bounded diagnostic logs only; never publish a failed prediction as a result.
            final Path diagnostics = folder.toAbsolutePath().resolve("failed-detection-" + job.jobId());
            Files.createDirectories(diagnostics);
            for (String name : List.of("pixel.log", "objects.log")) if (Files.exists(pending.resolve(name)))
                Files.copy(pending.resolve(name), diagnostics.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(diagnostics.resolve("failure.txt"), error.toString() + "\nNo prediction result was published.\n");
            if (error instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
            throw new IOException(error.getMessage() + "\nDiagnostic logs: " + diagnostics, error);
        } finally { if (!published) AnalysisFiles.deleteOwnedTemporary(pending); }
    }

    static SourcePixelReader.Bounds predictionBounds(AnalysisJob job, boolean preview, SourcePixelReader.Bounds area) {
        final var m = job.source().metadata();
        if (area != null) {
            if (!preview) throw new IllegalArgumentException("A test field can only be used for Preview. Run selected ROIs uses your complete ROI bounds.");
            if (area.width() > 256 || area.height() > 256 || area.maximumXExclusive() > m.width() || area.maximumYExclusive() > m.height())
                throw new IllegalArgumentException("Choose a preview field inside the image, no larger than 256 × 256 original pixels.");
            return area;
        }
        final var full = job.regions().isEmpty() ? new SourcePixelReader.Bounds(0, 0, m.width(), m.height()) : AnalysisService.bounds(job);
        return preview ? new SourcePixelReader.Bounds(full.minimumX() + Math.max(0, (full.width() - 256) / 2),
                full.minimumY() + Math.max(0, (full.height() - 256) / 2), Math.min(256, full.width()), Math.min(256, full.height())) : full;
    }
    private void requireSource(AnalysisJob job) {
        if (!job.source().equals(source.snapshot())) throw new IllegalStateException("Source pixels or metadata changed; result discarded");
    }
    private static void copyModel(DetectionPreset.Model model, Path to) throws IOException {
        if (Files.size(Path.of(model.path())) > 512L * 1024 * 1024) throw new IOException("Model is larger than the supported 512 MiB");
        Files.copy(Path.of(model.path()), to);
        if (!AnalysisFiles.sha256(to).equals(model.sha256())) throw new IOException("Model changed while it was copied");
    }
    static void validateShape(NumericNpy.Array array, SourcePixelReader.Bounds b, int z,
            AnalysisSelection.Mode mode, boolean identities) throws IOException {
        final int[] shape = array.shape();
        final int[] expected = mode == AnalysisSelection.Mode.STACK_3D
                ? new int[]{z, b.height(), b.width(), identities ? 1 : shape[shape.length - 1]}
                : new int[]{b.height(), b.width(), identities ? 1 : shape[shape.length - 1]};
        if (!Arrays.equals(shape, expected)) throw new IOException("Prediction axis order/dimensions do not match the captured source crop");
    }
    static List<Instance> instances(NumericNpy.Array labels, SourcePixelReader.Bounds b, int planes, int firstZ,
            BooleanSupplier cancel) throws IOException {
        if (labels.dtype().charAt(1) != 'u' && labels.dtype().charAt(1) != 'i') throw new IOException("Object identities must be integers, not class probabilities");
        final Map<Long, Accumulator> objects = new TreeMap<>();
        for (int z = 0; z < planes; z++) for (int y = 0; y < b.height(); y++) {
            NumericNpy.check(cancel);
            for (int x = 0; x < b.width(); x++) {
                final long id = (long) labels.value((z * b.height() + y) * b.width() + x);
                if (id < 0) throw new IOException("Negative object identity");
                if (id == 0) continue;
                if (!objects.containsKey(id) && objects.size() >= 300000) throw new IOException("Too many objects for an interactive review; use a smaller field");
                final var a = objects.computeIfAbsent(id, key -> new Accumulator());
                a.n++; a.x += b.minimumX() + x; a.y += b.minimumY() + y; a.z += firstZ - 1 + z;
                a.edge |= x == 0 || y == 0 || x == b.width() - 1 || y == b.height() - 1
                        || planes > 1 && (z == 0 || z == planes - 1);
            }
        }
        return objects.entrySet().stream().map(e -> { final var a = e.getValue();
            return new Instance(e.getKey(), 0, a.n, a.x / a.n, a.y / a.n, a.z / a.n, a.edge);
        }).toList();
    }
    private static final class Accumulator { long n; double x, y, z; boolean edge; }
    private static List<Signal> signals(AnalysisJob job, SourcePixelReader.Bounds b, NumericNpy.Array probabilities,
            int classes, DetectionPreset preset, BooleanSupplier cancel) throws IOException {
        final int n = Math.toIntExact(probabilities.size() / classes);
        final BitSet positive = new BitSet(n);
        for (int i = 0; i < n; i++) {
            if ((i & 8191) == 0) NumericNpy.check(cancel);
            double sum = 0;
            for (int c = 0; c < classes; c++) {
                final double p = probabilities.value(i * classes + c);
                if (!Double.isFinite(p) || p < -1e-6 || p > 1.000001) throw new IOException("Invalid pixel probabilities");
                sum += p;
            }
            if (Math.abs(sum - 1) > .02) throw new IOException("Pixel probabilities are not normalized class probabilities");
            if (probabilities.value(i * classes + preset.positiveClass() - 1) >= preset.probabilityThreshold()) positive.set(i);
        }
        final List<Signal> results = new ArrayList<>();
        for (final var roi : job.regions()) {
            final var mask = roi.rasterize(job.source().metadata().width(), job.source().metadata().height(), job.selection(), b, cancel);
            final var denominator = RegionalMeasurements.measure(List.of(mask), job.selection().mode() == AnalysisSelection.Mode.STACK_3D, job.measurementCalibration(),
                    java.util.Optional.empty(), cancel).get(0);
            long count = 0; int plane = 0;
            for (final var slice : mask.masks()) {
                final BitSet p = positive.get(plane * b.pixelCount(), (plane + 1) * b.pixelCount()); p.and(slice); count += p.cardinality(); plane++;
            }
            final Double fraction = denominator.sampleCount() == 0 ? null : (double) count / denominator.sampleCount();
            results.add(new Signal(roi.id(), roi.name(), roi.side().name(), count, denominator.sampleCount(), fraction,
                    fraction == null || denominator.areaMm2() == null ? null : fraction * denominator.areaMm2(),
                    fraction == null || denominator.volumeMm3() == null ? null : fraction * denominator.volumeMm3()));
        }
        return List.copyOf(results);
    }
    public static Result load(Path directory) throws IOException {
        final Record record = AnalysisFiles.load(directory.resolve("detection.json"), "atlasalign-detection-envelope-v1", Record.class);
        requireArtifact(record, "job.atlasalign-analysis.json");
        requireArtifact(record, "input.npy");
        requireArtifact(record, "probabilities.npy");
        requireArtifact(record, "pixel.ilp");
        if (record.preset().objectModel() != null) {
            requireArtifact(record, "identities.npy");
            requireArtifact(record, "objects.ilp");
        }
        for (final var e : record.artifacts().entrySet()) {
            if (!Path.of(e.getKey()).getFileName().toString().equals(e.getKey())
                    || !e.getValue().equals(AnalysisFiles.sha256(directory.resolve(e.getKey()))))
                throw new IOException("Saved prediction artifact is missing or changed: " + e.getKey()
                        + ". Re-run prediction from the captured input if this result is incomplete.");
        }
        final AnalysisJob checkpoint = new AnalysisJobStore().load(directory.resolve("job.atlasalign-analysis.json"));
        if (!checkpoint.equals(record.job()))
            throw new IOException("Saved prediction checkpoint does not match its captured source, plane, calibration or analysis setup.");
        record.preset().verifyInputCompatibility(record.job());
        validateStoredRecord(record);
        return new Result(directory.toAbsolutePath(), record);
    }

    private static void requireArtifact(final Record record, final String name) throws IOException {
        if (!record.artifacts().containsKey(name))
            throw new IOException("Saved prediction is incomplete: its checksum manifest does not include " + name + ". Re-run prediction from the captured input.");
    }

    private static void validateStoredRecord(final Record record) throws IOException {
        final var metadata = record.job().source().metadata();
        final var bounds = record.bounds();
        if (bounds.minimumX() < 0 || bounds.minimumY() < 0
                || (long) bounds.minimumX() + bounds.width() > metadata.width()
                || (long) bounds.minimumY() + bounds.height() > metadata.height())
            throw new IOException("Saved prediction crop is outside its captured source image.");
        if (record.previewOnly() && (bounds.width() > 256 || bounds.height() > 256))
            throw new IOException("Saved preview exceeds its 256 × 256 source-pixel limit; the result is not a valid preview artifact.");
        if (record.instances().size() > 300_000)
            throw new IOException("Saved prediction has too many objects for interactive review.");
        if (record.preset().objectModel() == null && !record.instances().isEmpty())
            throw new IOException("Saved prediction contains object identities without an object-classification model.");
        final Set<Long> ids = new HashSet<>();
        for (final Instance instance : record.instances()) {
            if (instance.id() <= 0 || instance.samples() <= 0 || !ids.add(instance.id())
                    || instance.x() < bounds.minimumX() || instance.x() > bounds.maximumXExclusive() - 1
                    || instance.y() < bounds.minimumY() || instance.y() > bounds.maximumYExclusive() - 1
                    || instance.z() < record.job().selection().firstSlice() - 1
                    || instance.z() > record.job().selection().lastSlice() - 1)
                throw new IOException("Saved prediction contains an invalid object identity or centre outside its captured crop/Z range.");
        }
        if (!record.classPredictions().isEmpty()) {
            try { DetectionClassTable.requireMatchingObjectIdentities(record.classPredictions(), record.instances()); }
            catch (IOException error) {
                throw new IOException("Saved prediction class rows do not match its object identities.", error);
            }
        }
    }
    private static void writeObjectTable(Path path, List<Instance> objects, List<DetectionClassTable.Prediction> classPredictions) throws IOException {
        try (var out = Files.newBufferedWriter(path)) {
            out.write("ilastik_time,object_id,predicted_class,raw_class_probabilities,source_x,source_y,source_z_zero_based,samples,touches_crop_boundary\n");
            final Map<DetectionClassTable.Key, DetectionClassTable.Prediction> classes = new HashMap<>();
            // CSV table rows are keyed by the actual ilastik time/object pair, never by row position.
            for (var p : classPredictions) classes.put(p.key(), p);
            for (var o : objects) {
                final var prediction = classes.get(new DetectionClassTable.Key(o.time(), o.id()));
                final String predicted = prediction == null ? "" : prediction.predictedClass();
                final String scores = prediction == null ? "" : AnalysisFiles.JSON.writeValueAsString(prediction.probabilities());
                out.write(o.time() + "," + o.id() + "," + AnalysisFiles.csv(predicted) + "," + AnalysisFiles.csv(scores) + ","
                        + o.x() + "," + o.y() + "," + o.z() + "," + o.samples() + "," + o.touchesCropBoundary() + "\n");
            }
        }
    }
    private static void writeSignals(Path path, List<Signal> rows) throws IOException {
        try (var out = Files.newBufferedWriter(path)) {
            out.write("roi_id,region,side,positive_samples,valid_samples,positive_fraction,positive_area_mm2,positive_volume_mm3,review_status\n");
            for (var r : rows) out.write(AnalysisFiles.csv(r.roiId()) + "," + AnalysisFiles.csv(r.name()) + "," + AnalysisFiles.csv(r.side()) + ","
                    + r.positiveSamples() + "," + r.validSamples() + "," + AnalysisFiles.csv(r.positiveFraction()) + ","
                    + AnalysisFiles.csv(r.positiveAreaMm2()) + "," + AnalysisFiles.csv(r.positiveVolumeMm3()) + ",UNREVIEWED\n");
        }
    }
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1e9; }
}
