package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.plugin.export.BioFormatsOmeTiffExporter;
import org.atlasalign.plugin.export.ExportRegionSelection;
import org.atlasalign.plugin.export.SourceRegionFootprint;

/** One immutable analysis job. Nothing writes to the live source, alignment, or ROIs. */
public final class AnalysisService {
    /** Native whole-parent origin for the source-local coordinates in an export. */
    public record NativeParentOffset(int x, int y) {
        public NativeParentOffset {
            if (x < 0 || y < 0) throw new IllegalArgumentException("Native parent offsets must be non-negative");
        }
    }
    public record Intensity(String regionId, int sourceChannel, String marker,
            long finiteSamples, long nonfiniteSamples, Long saturatedSamples,
            Double rawMean, Double rawSum, Double rawMinimum, Double rawMaximum) { }
    public record Result(Path directory, List<RegionalMeasurements.Result> regions,
            List<Intensity> intensities, List<RegionalMeasurements.Region> masks,
            Map<String, Double> seconds, List<String> warnings) {
        public Result {
            regions = List.copyOf(regions); intensities = List.copyOf(intensities);
            masks = List.copyOf(masks); seconds = Map.copyOf(seconds); warnings = List.copyOf(warnings);
        }
    }
    private final SourcePixelReader source;
    public AnalysisService(final SourcePixelReader source) { this.source = java.util.Objects.requireNonNull(source); }

    public Result run(final AnalysisJob job, final Path folder, final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress) throws IOException {
        return run(job, folder, cancelled, progress, job.measurementCalibration(), Map.of());
    }

    /**
     * Runs the same source-safe measurements with an explicit analysis-only
     * calibration and additional result provenance. The captured source
     * metadata in the job is never changed.
     */
    public Result run(final AnalysisJob job, final Path folder, final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress,
            final CalibrationMetadata measurementCalibration,
            final Map<String, Object> additionalManifest) throws IOException {
        return run(job, folder, cancelled, progress, measurementCalibration,
                additionalManifest, Optional.empty());
    }

    public Result run(final AnalysisJob job, final Path folder, final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress,
            final CalibrationMetadata measurementCalibration,
            final Map<String, Object> additionalManifest,
            final Optional<NativeParentOffset> nativeParentOffset) throws IOException {
        if (job.regions().isEmpty()) throw new IllegalArgumentException("Select at least one finished ROI for regional measurements");
        Objects.requireNonNull(measurementCalibration, "measurementCalibration");
        Objects.requireNonNull(additionalManifest, "additionalManifest");
        Objects.requireNonNull(nativeParentOffset, "nativeParentOffset");
        if (!Files.isDirectory(folder) || !Files.isWritable(folder)) throw new IOException("Choose an existing writable analysis folder");
        final Path destination = folder.toAbsolutePath().resolve("analysis-" + job.jobId());
        if (Files.exists(destination)) throw new IOException("This job already has output. Create a new run to preserve it.");
        final Path temporary = Files.createTempDirectory(folder.toAbsolutePath(), ".analysis-pending-");
        boolean published = false;
        final var timings = new LinkedHashMap<String, Double>();
        final var warnings = new ArrayList<String>();
        try {
            long start = System.nanoTime();
            progress.accept("Verifying source", 0.0); check(cancelled);
            requireSource(job.source());
            timings.put("sourceVerificationBefore", secondsSince(start));
            final var selection = job.selection();
            final var metadata = job.source().metadata();
            final var bounds = bounds(job);
            start = System.nanoTime();
            final List<RegionalMeasurements.Region> masks = new ArrayList<>();
            for (int i = 0; i < job.regions().size(); i++) {
                check(cancelled);
                progress.accept("Preparing exact masks · " + (i + 1) + "/" + job.regions().size(), .03 + .12 * i / job.regions().size());
                masks.add(job.regions().get(i).rasterize(metadata.width(), metadata.height(), selection, bounds, cancelled));
            }
            final var measured = RegionalMeasurements.measure(masks,
                    selection.mode() == AnalysisSelection.Mode.STACK_3D, measurementCalibration,
                    job.objectsProvided() ? Optional.of(job.objects()) : Optional.empty(), cancelled);
            timings.put("maskAndRegionalCalculation", secondsSince(start));
            progress.accept("Measuring source intensities", .16);
            final List<Intensity> intensities = intensities(job, masks, bounds, cancelled, progress, timings);
            final var all = new BitSet(bounds.pixelCount()); all.set(0, bounds.pixelCount());
            final var footprint = new SourceRegionFootprint(List.of(new ExportRegionSelection(1,
                    "analysis-context", "Unmasked analysis context", false, Set.of(1))),
                    metadata.width(), metadata.height(), bounds, all);
            final var writer = new BioFormatsOmeTiffExporter();
            // The enclosing operation verifies the actual source before and after all reads.
            final SourcePixelReader verifiedReader = new SourcePixelReader() {
                public SourceImageSnapshot snapshot() { return job.source(); }
                public PixelBlock readPlane(final int c, final int z, final int t, final Bounds b) {
                    check(cancelled); return source.readPlane(c, z, t, b);
                }
            };
            start = System.nanoTime();
            warnings.addAll(writer.writeAnalysisCrop(temporary.resolve("input.ome.tif"), job.sourceTitle(),
                    verifiedReader, footprint, selection, cancelled,
                    p -> progress.accept("Writing analysis input", .45 + .30 * p)).warnings());
            for (int i = 0; i < masks.size(); i++) {
                check(cancelled);
                warnings.addAll(writer.writeAnalysisMask(temporary.resolve(maskFile(i)), job.regions().get(i).name(),
                        metadata, masks.get(i), selection, cancelled).warnings());
                progress.accept("Writing exact masks · " + (i + 1) + "/" + masks.size(), .75 + .12 * (i + 1) / masks.size());
            }
            timings.put("inputAndMaskWriting", secondsSince(start));
            if (selection.mode() == AnalysisSelection.Mode.STACK_3D)
                warnings.add("A 2D outline is extruded through Z except for explicitly recorded per-plane refinements; anatomy at each depth is not independently registered.");
            if (selection.mode() == AnalysisSelection.Mode.STACK_3D && !job.hasVerifiedZSpacing())
                warnings.add("Z spacing has not been verified. ImageJ may supply a default depth of 1; volume and volume density are unavailable. Copied input metadata remains unchanged.");
            if (selection.mode() == AnalysisSelection.Mode.PROJECTION_2D)
                warnings.add("Existing projection: all measurements are 2D profiles/areas, not true 3D cells or volumes.");
            if (job.sourceContext().series().isBlank()) warnings.add("Original file series/resolution is not recorded. Verify the opened image has suitable resolution; a registration preview is not sufficient evidence for cell analysis.");
            if (!job.alignmentAccepted()) warnings.add("Alignment has not been accepted. Independent ROI anatomy requires review; this run does not grant anatomical acceptance.");
            if (!job.objectsProvided()) warnings.add("Objects were not supplied: counts and densities are unmeasured, not zero. No segmentation has run.");
            if (measured.stream().anyMatch(r -> !r.overlappingRegionIds().isEmpty()))
                warnings.add("Some ROIs overlap. Their counts and denominators are independent and must not be summed.");
            if (measured.stream().anyMatch(r -> r.areaMm2() == null && r.volumeMm3() == null))
                warnings.add("Physical area/volume is unavailable for some regions: inspect calibration. Raw pixel/voxel counts are retained.");
            new AnalysisJobStore().save(temporary.resolve("job.atlasalign-analysis.json"), job);
            writeTables(temporary, job, measured, intensities, nativeParentOffset);
            start = System.nanoTime();
            progress.accept("Checking source integrity", .90); check(cancelled);
            requireSource(job.source());
            timings.put("sourceVerificationAfter", secondsSince(start));
            final var manifest = new LinkedHashMap<String, Object>();
            manifest.put("schema", "atlasalign-analysis-results-v1"); manifest.put("jobId", job.jobId());
            manifest.put("dimensionOrder", "XYCZT"); manifest.put("sourceCoordinateConvention", "zero-based pixel centres; C/Z/T indices one-based");
            manifest.put("sourcePixelSha256", job.source().pixelSha256()); manifest.put("sourceMetadata", metadata);
            manifest.put("sourceContext", job.sourceContext()); manifest.put("sourceCropBounds", bounds);
            manifest.put("selection", selection); manifest.put("roiRevision", job.roiRevision());
            manifest.put("measurementCalibration", measurementCalibration);
            manifest.put("zSpacingEvidence", job.zSpacingEvidence());
            manifest.put("alignmentRevision", job.alignmentRevision()); manifest.put("alignmentAccepted", job.alignmentAccepted());
            manifest.put("objectAssignment", "nearest source pixel/voxel centre contained in exact mask; each supplied unique ID counted once per ROI");
            manifest.put("analysisVersion", "regional-foundation-v1");
            manifest.put("softwareCommit", softwareCommit());
            manifest.put("prediction", "NOT_RUN"); manifest.put("anatomyStatus", "REQUIRES_USER_REVIEW");
            manifest.put("regions", measured); manifest.put("rawIntensities", intensities);
            manifest.put("maskFiles", java.util.stream.IntStream.range(0, masks.size()).mapToObj(i ->
                    Map.of("roiId", masks.get(i).id(), "file", maskFile(i), "geometry", job.regions().get(i))).toList());
            manifest.put("seconds", timings); manifest.put("warnings", warnings.stream().distinct().toList());
            for (final var entry : additionalManifest.entrySet()) {
                if (manifest.containsKey(entry.getKey())) {
                    throw new IllegalArgumentException("Additional analysis manifest key is reserved: " + entry.getKey());
                }
                manifest.put(entry.getKey(), entry.getValue());
            }
            manifest.put("artifacts", artifactHashes(temporary, cancelled));
            new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(temporary.resolve("manifest.json").toFile(), manifest);
            check(cancelled);
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            published = true;
            progress.accept("Complete · input and measurements saved", 1.0);
            return new Result(destination, measured, intensities, masks, timings, warnings.stream().distinct().toList());
        } finally {
            if (!published) {
                try (var paths = Files.walk(temporary)) {
                    for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }
    private static String softwareCommit() {
        try {
            final var resource = AnalysisService.class.getResource("AnalysisService.class");
            if (resource != null && resource.openConnection() instanceof java.net.JarURLConnection jar) {
                final String build = jar.getManifest().getMainAttributes().getValue("Implementation-Build");
                if (build != null && !build.isBlank()) return build;
            }
        } catch (IOException error) { return "development-build"; }
        return "development-build";
    }
    private void requireSource(final SourceImageSnapshot expected) {
        if (!source.snapshot().equals(expected)) throw new IllegalStateException("Source pixels or metadata changed; analysis was not published");
    }
    private static String maskFile(final int index) { return String.format(java.util.Locale.ROOT, "roi-%03d-mask.ome.tif", index + 1); }
    private static void check(final BooleanSupplier cancelled) { if (cancelled.getAsBoolean()) throw new CancellationException("Analysis cancelled; no output published"); }
    private static double secondsSince(final long start) { return (System.nanoTime() - start) / 1_000_000_000.0; }

    static SourcePixelReader.Bounds bounds(final AnalysisJob job) {
        double minX = Double.POSITIVE_INFINITY, minY = minX, maxX = Double.NEGATIVE_INFINITY, maxY = maxX;
        for (final var roi : job.regions()) {
            final List<AnalysisRoi.Part> all = new ArrayList<>(roi.outline());
            roi.perSliceOutlines().values().forEach(all::addAll);
            for (final var part : all) for (final var v : part.vertices()) {
                minX = Math.min(minX, v.x()); minY = Math.min(minY, v.y());
                maxX = Math.max(maxX, v.x()); maxY = Math.max(maxY, v.y());
            }
        }
        // Retain context around outlines for future prediction; only masks define denominators.
        final int x = (int) Math.max(0, Math.floor(minX) - 16);
        final int y = (int) Math.max(0, Math.floor(minY) - 16);
        final int endX = (int) Math.min(job.source().metadata().width(), Math.ceil(maxX) + 17);
        final int endY = (int) Math.min(job.source().metadata().height(), Math.ceil(maxY) + 17);
        if (endX <= x || endY <= y) throw new IllegalArgumentException("ROI outlines do not intersect the source image");
        return new SourcePixelReader.Bounds(x, y, endX - x, endY - y);
    }
    private List<Intensity> intensities(final AnalysisJob job, final List<RegionalMeasurements.Region> regions,
            final SourcePixelReader.Bounds bounds, final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress, final Map<String, Double> timings) {
        final var selection = job.selection();
        final Accumulator[][] sums = new Accumulator[regions.size()][selection.channels().size()];
        for (int r = 0; r < regions.size(); r++) for (int c = 0; c < sums[r].length; c++) sums[r][c] = new Accumulator();
        final var masks = regions.stream().map(RegionalMeasurements.Region::masks).toList();
        long readNanos = 0, aggregateNanos = 0;
        int done = 0;
        for (int z = selection.firstSlice(); z <= selection.lastSlice(); z++) {
            for (int c = 0; c < selection.channels().size(); c++) {
                check(cancelled); long start = System.nanoTime();
                final var block = source.readPlane(selection.channels().get(c).sourceChannel(), z, selection.frame(), bounds);
                readNanos += System.nanoTime() - start;
                if (block.width() != bounds.width() || block.height() != bounds.height() || block.bitDepth() != job.source().metadata().bitDepth())
                    throw new IllegalStateException("Source block shape/type changed during analysis");
                start = System.nanoTime();
                final Object values = block instanceof SourcePixelReader.ByteBlock b ? b.pixels()
                        : block instanceof SourcePixelReader.UnsignedShortBlock s ? s.pixels() : ((SourcePixelReader.FloatBlock) block).pixels();
                for (int r = 0; r < regions.size(); r++) {
                    final BitSet mask = masks.get(r).get(z - selection.firstSlice());
                    for (int bit = mask.nextSetBit(0); bit >= 0; bit = mask.nextSetBit(bit + 1)) {
                        if ((bit & 4095) == 0) check(cancelled);
                        final double value = values instanceof byte[] b ? b[bit] & 255
                                : values instanceof short[] s ? s[bit] & 65535 : ((float[]) values)[bit];
                        sums[r][c].add(value, block.bitDepth());
                    }
                }
                aggregateNanos += System.nanoTime() - start;
                progress.accept("Reading and measuring plane " + (++done) + "/" + (selection.slices() * selection.channels().size()),
                        .16 + .27 * done / (selection.slices() * selection.channels().size()));
            }
        }
        timings.put("sourcePlaneLoading", readNanos / 1e9); timings.put("intensityAggregation", aggregateNanos / 1e9);
        final List<Intensity> result = new ArrayList<>();
        for (int r = 0; r < regions.size(); r++) for (int c = 0; c < sums[r].length; c++) {
            final var a = sums[r][c]; final var channel = selection.channels().get(c);
            result.add(new Intensity(regions.get(r).id(), channel.sourceChannel(), channel.marker(), a.n, a.nonfinite,
                    job.source().metadata().bitDepth() == 32 ? null : a.saturated,
                    a.n == 0 ? null : a.sum / a.n, a.n == 0 ? null : a.sum, a.n == 0 ? null : a.min, a.n == 0 ? null : a.max));
        }
        return result;
    }
    private static final class Accumulator {
        long n, nonfinite, saturated; double sum, correction, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        void add(final double value, final int depth) {
            if (!Double.isFinite(value)) { nonfinite++; return; }
            n++; if (depth == 8 && value == 255 || depth == 16 && value == 65535) saturated++;
            final double delta = value - correction; final double updated = sum + delta; correction = (updated - sum) - delta; sum = updated;
            min = Math.min(min, value); max = Math.max(max, value);
        }
    }
    private static List<Map<String, Object>> artifactHashes(final Path directory, final BooleanSupplier cancelled) throws IOException {
        final List<Map<String, Object>> entries = new ArrayList<>();
        try (var paths = Files.list(directory)) {
            for (final Path path : paths.sorted().toList()) {
                final java.security.MessageDigest digest;
                try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
                catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
                try (var in = Files.newInputStream(path)) { final byte[] buffer = new byte[65536]; int n; while ((n = in.read(buffer)) != -1) { check(cancelled); digest.update(buffer, 0, n); } }
                entries.add(Map.of("file", path.getFileName().toString(), "sizeBytes", Files.size(path),
                        "sha256", java.util.HexFormat.of().formatHex(digest.digest())));
            }
        }
        return entries;
    }
    private static void writeTables(final Path directory, final AnalysisJob job,
            final List<RegionalMeasurements.Result> regions, final List<Intensity> intensities,
            final Optional<NativeParentOffset> nativeParentOffset) throws IOException {
        Files.writeString(directory.resolve("regions.csv"), regionalCsv(job, regions));
        writeAdditionalTables(directory, job, intensities, nativeParentOffset);
    }
    static String regionalCsv(final AnalysisJob job, final List<RegionalMeasurements.Result> regions) {
        final StringBuilder table = new StringBuilder("animal_id,section_id,roi_id,roi_name,side,mode,samples,objects,area_mm2,volume_mm3,objects_per_mm2,objects_per_mm3,overlap_roi_ids,status\n");
        for (final var r : regions) row(table, job.animalId(), job.sectionId(), r.regionId(), r.regionName(), r.side(), job.selection().mode().name(),
                r.sampleCount(), r.objectCount(), r.areaMm2(), r.volumeMm3(), r.objectsPerMm2(), r.objectsPerMm3(),
                String.join(";", r.overlappingRegionIds()), r.measurementStatus());
        return table.toString();
    }
    private static void writeAdditionalTables(final Path directory, final AnalysisJob job,
            final List<Intensity> intensities,
            final Optional<NativeParentOffset> nativeParentOffset) throws IOException {
        final StringBuilder signal = new StringBuilder("roi_id,source_channel,marker,finite_samples,nonfinite_samples,saturated_samples,raw_mean,raw_sum,raw_min,raw_max\n");
        for (final var i : intensities) row(signal, i.regionId(), i.sourceChannel(), i.marker(), i.finiteSamples(), i.nonfiniteSamples(), i.saturatedSamples(),
                i.rawMean(), i.rawSum(), i.rawMinimum(), i.rawMaximum());
        Files.writeString(directory.resolve("raw-intensities.csv"), signal);
        final StringBuilder objects = new StringBuilder(nativeParentOffset.isPresent()
                ? "object_id,source_x,source_y,source_z,native_parent_x,native_parent_y\n"
                : "object_id,source_x,source_y,source_z\n");
        for (final var o : job.objects()) {
            if (nativeParentOffset.isPresent()) {
                final var offset = nativeParentOffset.orElseThrow();
                row(objects, o.id(), o.sourceX(), o.sourceY(), o.sourceZ(),
                        o.sourceX() + offset.x(), o.sourceY() + offset.y());
            } else row(objects, o.id(), o.sourceX(), o.sourceY(), o.sourceZ());
        }
        if (job.objectsProvided()) Files.writeString(directory.resolve("object-centres.csv"), objects);
    }
    static void row(final StringBuilder table, final Object... fields) {
        for (int i = 0; i < fields.length; i++) {
            if (i != 0) table.append(',');
            if (fields[i] == null) continue;
            String value = fields[i].toString();
            // Spreadsheet formula safety for user-authored names; numeric fields stay numeric.
            if (fields[i] instanceof String && value.stripLeading().matches("^[=+@-].*")) value = "'" + value;
            table.append('"').append(value.replace("\"", "\"\"")).append('"');
        }
        table.append('\n');
    }
}
