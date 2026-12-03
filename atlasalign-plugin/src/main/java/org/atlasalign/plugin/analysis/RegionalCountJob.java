package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.core.CalibrationFieldStatus;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.plugin.source.SourceCoordinateMapping;

/**
 * Persisted, editable regional-count proposal and the saved prediction/review
 * runs made from it. Atlas placement remains a proposal until the normal
 * review controller separately accepts it.
 */
public final class RegionalCountJob {
    public static final String SCHEMA = "atlasalign-regional-count-v1";
    public static final String FILE_NAME = "regional-count.atlasalign.json";

    public enum Status {
        READY_TO_RUN,
        PREDICTION_SAVED,
        REVIEW_INCOMPLETE,
        REVIEWED,
        EXPORTED,
        STALE
    }

    public enum ScaleSupport { SUPPORTED, UNCERTAIN }

    /** Evidence keeps the overview/review space distinct from native pixels. */
    public record CaptureProvenance(String inputKey, String atlasIdentitySha256,
            String reviewedSourcePixelSha256, int reviewedSourceWidth,
            int reviewedSourceHeight, AnalysisJob.SourceContext reviewedSourceContext,
            String sourceMappingIdentity, String sourceMappingEvidence,
            int reviewedParentOffsetX, int reviewedParentOffsetY,
            SourcePixelReader.Bounds nativeSectionBounds,
            long reviewRevision, boolean alignmentAccepted,
            int atlasLevel, double sagittalTiltDegrees,
            double horizontalTiltDegrees, String hipAcronym,
            int hipRegionId, ScaleSupport scaleSupport,
            List<String> scaleReasons) {
        public CaptureProvenance {
            requireHash(inputKey, "inputKey");
            requireHash(atlasIdentitySha256, "atlas identity");
            requireHash(reviewedSourcePixelSha256, "reviewed source identity");
            if (reviewedSourceWidth <= 0 || reviewedSourceHeight <= 0
                    || reviewedParentOffsetX < 0 || reviewedParentOffsetY < 0
                    || reviewRevision < 0 || atlasLevel < 0 || hipRegionId <= 0) {
                throw new IllegalArgumentException("Regional count capture provenance is invalid");
            }
            Objects.requireNonNull(reviewedSourceContext, "reviewedSourceContext");
            if (Objects.requireNonNull(sourceMappingIdentity, "sourceMappingIdentity").isBlank()
                    || Objects.requireNonNull(sourceMappingEvidence, "sourceMappingEvidence").isBlank()
                    || Objects.requireNonNull(hipAcronym, "hipAcronym").isBlank()) {
                throw new IllegalArgumentException("Regional count capture provenance is incomplete");
            }
            Objects.requireNonNull(nativeSectionBounds, "nativeSectionBounds");
            Objects.requireNonNull(scaleSupport, "scaleSupport");
            scaleReasons = List.copyOf(scaleReasons);
            if (!Double.isFinite(sagittalTiltDegrees)
                    || !Double.isFinite(horizontalTiltDegrees)) {
                throw new IllegalArgumentException("Captured cutting-plane tilt is invalid");
            }
            if (reviewedParentOffsetX != reviewedSourceContext.parentOffsetX()
                    || reviewedParentOffsetY != reviewedSourceContext.parentOffsetY()) {
                throw new IllegalArgumentException("Reviewed parent offsets do not match the captured source context");
            }
            if (scaleSupport == ScaleSupport.SUPPORTED && !scaleReasons.isEmpty()) {
                throw new IllegalArgumentException("Supported physical scale cannot have uncertainty reasons");
            }
            if (scaleSupport == ScaleSupport.UNCERTAIN && scaleReasons.isEmpty()) {
                throw new IllegalArgumentException("Uncertain physical scale needs a reason");
            }
        }
    }

    /** Immutable link to an exact detection and any reviewed export. */
    public record Run(String runId, String analysisJobId, long roiRevision,
            String outlineSha256, String predictionDirectory,
            String predictionSha256,
            Optional<DetectionReview.Snapshot> review,
            Optional<String> exportDirectory, Optional<String> exportJobId) {
        public Run {
            if (Objects.requireNonNull(runId, "runId").isBlank()
                    || Objects.requireNonNull(analysisJobId, "analysisJobId").isBlank()
                    || roiRevision < 0 || Objects.requireNonNull(predictionDirectory, "predictionDirectory").isBlank()) {
                throw new IllegalArgumentException("Regional count run identity is invalid");
            }
            requireHash(outlineSha256, "outline identity");
            requireHash(predictionSha256, "prediction identity");
            review = Objects.requireNonNull(review, "review");
            exportDirectory = Objects.requireNonNull(exportDirectory, "exportDirectory");
            exportJobId = Objects.requireNonNull(exportJobId, "exportJobId");
            if (exportDirectory.isPresent() != exportJobId.isPresent()) {
                throw new IllegalArgumentException("Regional count export reference is incomplete");
            }
        }
        Run withReview(final DetectionReview.Snapshot updated) {
            return new Run(runId, analysisJobId, roiRevision, outlineSha256,
                    predictionDirectory, predictionSha256, Optional.of(updated),
                    exportDirectory, exportJobId);
        }
        Run withExport(final AnalysisService.Result result, final String jobId) {
            return new Run(runId, analysisJobId, roiRevision, outlineSha256,
                    predictionDirectory, predictionSha256, review,
                    Optional.of(result.directory().toAbsolutePath().toString()), Optional.of(jobId));
        }
    }

    public record Snapshot(String schema, AnalysisJob analysisJob,
            DetectionPreset preset, List<RegionalCountSide> sides,
            CaptureProvenance provenance, String outlineSha256,
            List<Run> runs) {
        public Snapshot {
            if (!SCHEMA.equals(schema)) throw new IllegalArgumentException("Unsupported regional count snapshot");
            Objects.requireNonNull(analysisJob, "analysisJob");
            Objects.requireNonNull(preset, "preset");
            sides = List.copyOf(sides);
            Objects.requireNonNull(provenance, "provenance");
            requireHash(outlineSha256, "outline identity");
            runs = List.copyOf(runs);
            if (analysisJob.regions().size() != sides.size()
                    || analysisJob.regions().stream().map(AnalysisRoi::id).distinct().count() != sides.size()
                    || !analysisJob.regions().stream().map(AnalysisRoi::id).toList()
                            .equals(sides.stream().map(RegionalCountSide::roiId).toList())) {
                throw new IllegalArgumentException("Regional count sides and editable outlines do not match");
            }
            if (!outlineSha256.equals(RegionalCountJob.outlineSha256(analysisJob.regions()))) {
                throw new IllegalArgumentException("Regional count outline identity does not match its saved polygons");
            }
            if (analysisJob.source().metadata().width() != provenance.nativeSectionBounds().width()
                    || analysisJob.source().metadata().height() != provenance.nativeSectionBounds().height()
                    || analysisJob.sourceContext().parentOffsetX() != provenance.nativeSectionBounds().minimumX()
                    || analysisJob.sourceContext().parentOffsetY() != provenance.nativeSectionBounds().minimumY()) {
                throw new IllegalArgumentException("Native section metadata and parent offset do not match the captured source crop");
            }
            final var ids = runs.stream().map(Run::runId).toList();
            if (ids.stream().distinct().count() != ids.size()) {
                throw new IllegalArgumentException("Regional count run IDs must be unique");
            }
        }
    }

    /** JSON-only representation: Jackson has no built-in Optional support. */
    record SnapshotFile(String schema, AnalysisJob analysisJob,
            DetectionPreset preset, List<RegionalCountSide> sides,
            CaptureProvenance provenance, String outlineSha256,
            List<RunFile> runs) {
        SnapshotFile {
            sides = List.copyOf(sides);
            runs = List.copyOf(runs);
        }

        static SnapshotFile from(final Snapshot snapshot) {
            return new SnapshotFile(snapshot.schema(), snapshot.analysisJob(),
                    snapshot.preset(), snapshot.sides(), snapshot.provenance(),
                    snapshot.outlineSha256(), snapshot.runs().stream()
                            .map(RunFile::from).toList());
        }

        Snapshot toSnapshot() {
            return new Snapshot(schema, analysisJob, preset, sides, provenance,
                    outlineSha256, runs.stream().map(RunFile::toRun).toList());
        }
    }

    /** Optional domain values are stored as ordinary nullable JSON fields. */
    record RunFile(String runId, String analysisJobId, long roiRevision,
            String outlineSha256, String predictionDirectory,
            String predictionSha256, DetectionReview.Snapshot review,
            String exportDirectory, String exportJobId) {
        static RunFile from(final Run run) {
            return new RunFile(run.runId(), run.analysisJobId(),
                    run.roiRevision(), run.outlineSha256(),
                    run.predictionDirectory(), run.predictionSha256(),
                    run.review().orElse(null), run.exportDirectory().orElse(null),
                    run.exportJobId().orElse(null));
        }

        Run toRun() {
            return new Run(runId, analysisJobId, roiRevision, outlineSha256,
                    predictionDirectory, predictionSha256,
                    Optional.ofNullable(review), Optional.ofNullable(exportDirectory),
                    Optional.ofNullable(exportJobId));
        }
    }

    private AnalysisJob analysisJob;
    private final DetectionPreset preset;
    private final List<RegionalCountSide> sides;
    private final CaptureProvenance provenance;
    private final List<Run> runs;
    private final SourcePixelReader source;
    private final SourceCoordinateMapping mapping;
    private final Path sectionDirectory;
    private final LocalIlastik.Runner detectionRunner;
    private boolean savePending;

    RegionalCountJob(final AnalysisJob analysisJob, final DetectionPreset preset,
            final List<RegionalCountSide> sides, final CaptureProvenance provenance,
            final List<Run> runs, final SourcePixelReader source,
            final SourceCoordinateMapping mapping, final Path sectionDirectory) {
        this(analysisJob, preset, sides, provenance, runs, source, mapping,
                sectionDirectory, LocalIlastik::run);
    }

    RegionalCountJob(final AnalysisJob analysisJob, final DetectionPreset preset,
            final List<RegionalCountSide> sides, final CaptureProvenance provenance,
            final List<Run> runs, final SourcePixelReader source,
            final SourceCoordinateMapping mapping, final Path sectionDirectory,
            final LocalIlastik.Runner detectionRunner) {
        this.analysisJob = Objects.requireNonNull(analysisJob, "analysisJob");
        this.preset = Objects.requireNonNull(preset, "preset");
        this.sides = List.copyOf(sides);
        this.provenance = Objects.requireNonNull(provenance, "provenance");
        this.runs = new ArrayList<>(runs);
        this.source = Objects.requireNonNull(source, "source");
        this.mapping = Objects.requireNonNull(mapping, "mapping");
        this.sectionDirectory = Objects.requireNonNull(sectionDirectory, "sectionDirectory").toAbsolutePath();
        this.detectionRunner = Objects.requireNonNull(detectionRunner, "detectionRunner");
        validateAttachedSource();
        snapshot();
    }

    public synchronized AnalysisJob analysisJob() { return analysisJob; }
    public DetectionPreset preset() { return preset; }
    public List<RegionalCountSide> sides() { return sides; }
    public CaptureProvenance provenance() { return provenance; }
    public boolean densityAvailable() { return provenance.scaleSupport() == ScaleSupport.SUPPORTED; }
    public String supportIndicator() {
        return densityAvailable() ? "SUPPORTED · physical XY scale verified"
                : "UNCERTAIN · physical density omitted; see scale reasons";
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(SCHEMA, analysisJob, preset, sides, provenance,
                outlineSha256(analysisJob.regions()), List.copyOf(runs));
    }

    /** True when the latest in-memory change still needs a successful save. */
    public synchronized boolean savePending() { return savePending; }

    static Snapshot loadSnapshot(final Path file) throws IOException {
        try {
            return AnalysisFiles.load(file, SCHEMA, SnapshotFile.class)
                    .toSnapshot();
        } catch (RuntimeException error) {
            throw new IOException("The saved regional-count proposal is corrupt or could not be restored.", error);
        }
    }

    public synchronized Status status() {
        final Optional<String> current = currentRunId();
        if (current.isEmpty()) return runs.isEmpty() ? Status.READY_TO_RUN : Status.STALE;
        final Run run = findRun(current.orElseThrow());
        if (run.review().isEmpty()) return Status.PREDICTION_SAVED;
        final DetectionReview.Snapshot review = run.review().orElseThrow();
        if (!review.complete()) return Status.REVIEW_INCOMPLETE;
        return run.exportDirectory().isPresent() ? Status.EXPORTED : Status.REVIEWED;
    }

    /** Current run for the saved outlines, if one exists and still verifies. */
    public synchronized Optional<String> currentRunId() {
        final String currentOutline = outlineSha256(analysisJob.regions());
        for (int i = runs.size() - 1; i >= 0; i--) {
            final Run run = runs.get(i);
            if (run.roiRevision() != analysisJob.roiRevision()
                    || !run.outlineSha256().equals(currentOutline)
                    || !run.analysisJobId().equals(analysisJob.jobId())) continue;
            try {
                final Path record = Path.of(run.predictionDirectory()).resolve("detection.json");
                if (Files.isRegularFile(record)
                        && run.predictionSha256().equals(AnalysisFiles.sha256(record))) {
                    return Optional.of(run.runId());
                }
            } catch (IOException | RuntimeException ignored) {
                // A missing/corrupt saved prediction is not a current result.
            }
        }
        return Optional.empty();
    }

    /**
     * Rebinds reviewer-approved vertex edits. Region identities and side labels
     * stay fixed, and the saved prediction becomes stale until a fresh run.
     */
    public synchronized void replaceOutlines(final long expectedRoiRevision,
            final List<AnalysisRoi> edited) throws IOException {
        if (analysisJob.roiRevision() != expectedRoiRevision) {
            throw new IllegalStateException("The regional outline changed while these edits were being prepared; reload it before applying.");
        }
        final List<AnalysisRoi> checked = rebind(edited);
        final AnalysisJob candidate = copyJob(analysisJob, UUID.randomUUID().toString(),
                Math.addExact(analysisJob.roiRevision(), 1), checked,
                false, List.of(), "");
        // Existing zero-support records remain editable: a user may need more
        // than one vertex move to bring a side back onto the native pixels.
        // A previously valid side cannot be edited into an empty mask.
        validateOutlines(candidate, emptyNativeSupportRegionIds(analysisJob));
        analysisJob = candidate;
        save(sectionDirectory);
    }

    /** Named alias for the GUI path that reapplies one reviewed vertex edit. */
    public synchronized void rebindApprovedOutlines(final long expectedRoiRevision,
            final List<AnalysisRoi> edited) throws IOException {
        replaceOutlines(expectedRoiRevision, edited);
    }

    /** Runs the saved ilastik preset against the exact native section source. */
    public synchronized DetectionService.Result runDetection(
            final Path outputFolder, final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress) throws IOException {
        Objects.requireNonNull(outputFolder, "outputFolder");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(progress, "progress");
        requireCurrentOutlinesValid();
        if (currentRunId().isPresent()) {
            throw new IllegalStateException("This regional outline already has a saved prediction; review it or edit the outline before running again.");
        }
        analysisJob = copyJob(analysisJob, UUID.randomUUID().toString(),
                analysisJob.roiRevision(), analysisJob.regions(),
                analysisJob.objectsProvided(), analysisJob.objects(), analysisJob.objectProvenance());
        save(sectionDirectory);
        final DetectionService.Result result;
        try {
            result = new DetectionService(source, detectionRunner).run(analysisJob, preset,
                    outputFolder, false, cancelled, progress);
        } catch (IOException | RuntimeException failure) {
            save(sectionDirectory);
            throw failure;
        }
        final Path detectionRecord = result.directory().resolve("detection.json");
        final Run run = new Run(UUID.randomUUID().toString(), analysisJob.jobId(),
                analysisJob.roiRevision(), outlineSha256(analysisJob.regions()),
                result.directory().toAbsolutePath().toString(), AnalysisFiles.sha256(detectionRecord),
                Optional.empty(), Optional.empty(), Optional.empty());
        runs.add(run);
        save(sectionDirectory);
        return result;
    }

    /** Reopens a saved prediction and its separately saved reviewer decisions. */
    public synchronized DetectionReview openReview(final String runId) throws IOException {
        final Run run = findRun(runId);
        requireCurrentOutlinesValid();
        final DetectionService.Result prediction = loadPrediction(run);
        final DetectionReview review = new DetectionReview(prediction, run.predictionSha256());
        run.review().ifPresent(review::restore);
        return review;
    }

    /** Saves corrections into this sidecar so review resumes after a restart. */
    public synchronized void saveReview(final String runId,
            final DetectionReview review) throws IOException {
        final Run run = findRun(runId);
        requireCurrentOutlinesValid();
        if (!run.predictionSha256().equals(review.snapshot().detectionSha256())) {
            throw new IllegalArgumentException("Corrections belong to a different saved regional prediction");
        }
        final DetectionService.Result prediction = loadPrediction(run);
        final DetectionReview checked = new DetectionReview(prediction, run.predictionSha256());
        checked.restore(review.snapshot());
        runs.set(runs.indexOf(run), run.withReview(checked.snapshot()));
        save(sectionDirectory);
    }

    /** Builds a measurement job only from a completed review of current outlines. */
    public synchronized AnalysisJob reviewedMeasurementJob(final String runId,
            final DetectionReview review) throws IOException {
        requireCurrentOutlinesValid();
        requireCurrentRun(runId);
        final Run run = findRun(runId);
        if (!run.predictionSha256().equals(review.snapshot().detectionSha256())) {
            throw new IllegalArgumentException("Review belongs to a different regional prediction");
        }
        final DetectionReview.Snapshot saved = run.review().orElseThrow(
                () -> new IllegalArgumentException("Save the object review before exporting counts"));
        if (!saved.equals(review.snapshot())) {
            throw new IllegalArgumentException("Save the latest object review before exporting counts");
        }
        if (!review.snapshot().complete()) {
            throw new IllegalArgumentException("Finish reviewing every detected object before exporting counts");
        }
        final AnalysisJob measurement = review.measurementJob();
        if (!measurement.regions().equals(analysisJob.regions())
                || !measurement.source().equals(analysisJob.source())) {
            throw new IllegalStateException("Reviewed measurement no longer matches the captured regional outlines and native source");
        }
        return measurement;
    }

    /** Exports reviewed identities with exact regional denominators and masks. */
    public synchronized AnalysisService.Result exportReviewed(final String runId,
            final DetectionReview review, final Path outputFolder,
            final BooleanSupplier cancelled,
            final BiConsumer<String, Double> progress) throws IOException {
        final AnalysisJob measurement = reviewedMeasurementJob(runId, review);
        final var calibration = measurementCalibrationForExport(measurement);
        final Map<String, Object> regionalManifest = new java.util.LinkedHashMap<>();
        regionalManifest.put("schema", "atlasalign-regional-count-export-v1");
        regionalManifest.put("inputKey", provenance.inputKey());
        regionalManifest.put("hipAcronym", provenance.hipAcronym());
        regionalManifest.put("hipRegionId", provenance.hipRegionId());
        regionalManifest.put("atlasIdentitySha256", provenance.atlasIdentitySha256());
        regionalManifest.put("alignmentRevision", provenance.reviewRevision());
        regionalManifest.put("alignmentAccepted", provenance.alignmentAccepted());
        regionalManifest.put("roiRevision", analysisJob.roiRevision());
        regionalManifest.put("outlineSha256", outlineSha256(analysisJob.regions()));
        regionalManifest.put("visibleSides", sides);
        regionalManifest.put("biologicalSideStatus", sides.stream()
                .allMatch(side -> side.biologicalSide() != ReviewerRoiSide.UNKNOWN)
                ? "KNOWN_FROM_CONFIRMED_ORIENTATION" : "UNKNOWN_FOR_AT_LEAST_ONE_VISIBLE_SIDE");
        regionalManifest.put("coordinateMapping", Map.of(
                "identity", provenance.sourceMappingIdentity(),
                "evidence", provenance.sourceMappingEvidence(),
                "reviewedPixelSpace", "whole reviewed parent image; pixel centres",
                "nativePixelSpace", "native section crop; pixel centres",
                "reviewedSectionParentOffset", Map.of("x", provenance.reviewedParentOffsetX(), "y", provenance.reviewedParentOffsetY()),
                "nativeSectionParentBounds", provenance.nativeSectionBounds()));
        regionalManifest.put("densitySupport", Map.of(
                "status", provenance.scaleSupport().name(),
                "physicalDensityExported", densityAvailable(),
                "reasons", provenance.scaleReasons()));
        final AnalysisService.Result exported = new AnalysisService(source).run(
                measurement, outputFolder, cancelled, progress, calibration,
                Map.of("regionalCount", regionalManifest),
                Optional.of(new AnalysisService.NativeParentOffset(
                        provenance.nativeSectionBounds().minimumX(),
                        provenance.nativeSectionBounds().minimumY())));
        final Run run = findRun(runId);
        runs.set(runs.indexOf(run), run.withExport(exported, measurement.jobId()));
        save(sectionDirectory);
        return exported;
    }

    private CalibrationMetadata measurementCalibrationForExport(final AnalysisJob measurement) {
        if (densityAvailable()) return measurement.measurementCalibration();
        final var raw = measurement.source().metadata().calibration();
        // Keep all counts/masks, but remove every physical area/volume basis
        // before AnalysisService writes regions.csv and its manifest.
        return new CalibrationMetadata(Double.NaN, Double.NaN, Double.NaN,
                raw.frameInterval(), "", raw.timeUnit());
    }

    /** Atomically saves the proposal, run pointers and corrections beside its section. */
    public synchronized Path save(final Path directory) throws IOException {
        savePending = true;
        try {
            final Path section = Objects.requireNonNull(directory, "directory").toAbsolutePath();
            Files.createDirectories(section);
            if (!Files.isDirectory(section) || !Files.isWritable(section)) {
                throw new IOException("Choose an existing writable regional-count section folder");
            }
            final Path file = section.resolve(FILE_NAME);
            AnalysisFiles.save(file, SCHEMA, SnapshotFile.from(snapshot()));
            savePending = false;
            return file;
        } catch (IOException failure) {
            // Keep the in-memory proposal, run, or reviewer edits intact. The
            // caller can retry with save(...) after the storage problem clears.
            throw failure;
        } catch (RuntimeException failure) {
            throw new IOException("Could not save the regional-count proposal. Its in-memory edits are retained; retry the save after fixing the storage problem.", failure);
        }
    }

    static String outlineSha256(final List<AnalysisRoi> regions) {
        final StringBuilder canonical = new StringBuilder("atlasalign-native-roi-geometry-v1\n");
        for (final AnalysisRoi roi : regions) {
            canonical.append(roi.id()).append('\n').append(roi.side()).append('\n');
            appendParts(canonical, roi.outline());
            roi.perSliceOutlines().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> { canonical.append("z=").append(entry.getKey()).append('\n'); appendParts(canonical, entry.getValue()); });
            canonical.append("exclusions\n");
            appendParts(canonical, roi.exclusions());
        }
        return AnalysisJobStore.hash(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void appendParts(final StringBuilder canonical, final List<AnalysisRoi.Part> parts) {
        for (final AnalysisRoi.Part part : parts) {
            canonical.append(part.id()).append('|').append(part.operation()).append('\n');
            for (final AnalysisRoi.Vertex vertex : part.vertices()) {
                canonical.append(vertex.id()).append('|').append(Double.toHexString(vertex.x()))
                        .append('|').append(Double.toHexString(vertex.y())).append('\n');
            }
        }
    }

    private List<AnalysisRoi> rebind(final List<AnalysisRoi> edited) {
        Objects.requireNonNull(edited, "edited");
        if (edited.size() != sides.size()) throw new IllegalArgumentException("Keep both visible HIP outlines; change vertices only.");
        final Map<String, AnalysisRoi> byId = new HashMap<>();
        for (final AnalysisRoi roi : edited) {
            if (byId.put(roi.id(), roi) != null) throw new IllegalArgumentException("Regional outline IDs must remain unique");
        }
        final List<AnalysisRoi> result = new ArrayList<>();
        for (final AnalysisRoi original : analysisJob.regions()) {
            final AnalysisRoi replacement = byId.remove(original.id());
            if (replacement == null || replacement.side() != original.side()) {
                throw new IllegalArgumentException("Keep each regional outline ID and biological-side label unchanged");
            }
            result.add(new AnalysisRoi(original.id(), original.name(), original.side(),
                    replacement.outline(), replacement.perSliceOutlines(), replacement.exclusions(),
                    original.guideDescription()));
        }
        if (!byId.isEmpty()) throw new IllegalArgumentException("Unknown regional outline ID");
        return List.copyOf(result);
    }

    private static AnalysisJob copyJob(final AnalysisJob source, final String jobId,
            final long roiRevision, final List<AnalysisRoi> regions,
            final boolean objectsProvided, final List<RegionalMeasurements.ObjectCentre> objects,
            final String objectProvenance) {
        return new AnalysisJob(source.schema(), jobId, source.animalId(), source.sectionId(),
                source.sourceTitle(), source.source(), source.sourceContext(), source.alignmentRevision(),
                roiRevision, source.alignmentAccepted(), source.selection(), regions,
                objectsProvided, objects, objectProvenance, source.zSpacingEvidence(), source.planeContext());
    }

    private void validateOutlines(final AnalysisJob candidate) {
        validateOutlines(candidate, java.util.Set.of());
    }

    private void validateOutlines(final AnalysisJob candidate,
            final java.util.Set<String> allowEmptyRegionIds) {
        for (final AnalysisRoi roi : candidate.regions()) {
            validateParts(roi.outline());
            validateParts(roi.exclusions());
            roi.perSliceOutlines().values().forEach(RegionalCountJob::validateParts);
        }
        validateNativeSupport(candidate, sides, allowEmptyRegionIds);
    }

    private java.util.Set<String> emptyNativeSupportRegionIds(
            final AnalysisJob candidate) {
        return findEmptyNativeSupportRegions(candidate);
    }

    private void requireCurrentOutlinesValid() throws IOException {
        try {
            validateOutlines(analysisJob);
        } catch (IllegalArgumentException error) {
            throw new IOException(error.getMessage(), error);
        }
    }

    static void validateNativeSupport(final AnalysisJob candidate,
            final List<RegionalCountSide> sides,
            final java.util.Set<String> allowEmptyRegionIds) {
        for (final String regionId : findEmptyNativeSupportRegions(candidate)) {
            if (allowEmptyRegionIds.contains(regionId)) continue;
            final RegionalCountSide side = sides.stream()
                    .filter(value -> value.roiId().equals(regionId))
                    .findFirst().orElse(null);
            throw noNativeSupport(regionId, side);
        }
    }

    private static java.util.Set<String> findEmptyNativeSupportRegions(
            final AnalysisJob candidate) {
        final SourceImageMetadata metadata = candidate.source().metadata();
        final SourcePixelReader.Bounds bounds = AnalysisService.bounds(candidate);
        final java.util.Set<String> empty = new java.util.LinkedHashSet<>();
        for (final AnalysisRoi roi : candidate.regions()) {
            final var rasterized = roi.rasterize(metadata.width(), metadata.height(),
                    candidate.selection(), bounds, () -> false);
            final long support = rasterized.masks().stream()
                    .mapToLong(java.util.BitSet::cardinality).sum();
            if (support == 0) empty.add(roi.id());
        }
        return java.util.Set.copyOf(empty);
    }

    static IllegalArgumentException noNativeSupport(final String regionId,
            final RegionalCountSide side) {
        final String visibleSide = side == null ? "region " + regionId
                : "visible " + side.visibleSide().name().toLowerCase()
                        .replace('_', ' ');
        return new IllegalArgumentException("The HIP outline for " + visibleSide
                + " has no native pixels on this section. Edit or recapture this side before detection, review, or export.");
    }

    private static void validateParts(final List<AnalysisRoi.Part> parts) {
        for (final AnalysisRoi.Part part : parts) {
            final List<AnalysisRoi.Vertex> vertices = part.vertices();
            final long distinct = vertices.stream().map(v -> Double.toHexString(v.x()) + "," + Double.toHexString(v.y())).distinct().count();
            if (distinct < 3 || Math.abs(signedArea(vertices)) <= 1e-8) {
                throw new IllegalArgumentException("Regional polygons must have at least three distinct vertices and nonzero area");
            }
        }
    }

    private static double signedArea(final List<AnalysisRoi.Vertex> vertices) {
        double twiceArea = 0.0;
        for (int i = 0; i < vertices.size(); i++) {
            final var a = vertices.get(i);
            final var b = vertices.get((i + 1) % vertices.size());
            twiceArea += a.x() * b.y() - b.x() * a.y();
        }
        return twiceArea * 0.5;
    }

    private Run findRun(final String runId) {
        return runs.stream().filter(run -> run.runId().equals(runId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Saved regional prediction no longer exists"));
    }

    private DetectionService.Result loadPrediction(final Run run) throws IOException {
        final Path directory = Path.of(run.predictionDirectory());
        final Path record = directory.resolve("detection.json");
        if (!Files.isRegularFile(record) || !run.predictionSha256().equals(AnalysisFiles.sha256(record))) {
            throw new IOException("Saved regional prediction is missing or changed; run the current outline again");
        }
        final DetectionService.Result loaded = DetectionService.load(directory);
        if (!loaded.record().job().jobId().equals(run.analysisJobId())
                || loaded.record().job().roiRevision() != run.roiRevision()
                || !outlineSha256(loaded.record().job().regions()).equals(run.outlineSha256())) {
            throw new IOException("Saved regional prediction belongs to another outline revision");
        }
        return loaded;
    }

    private void requireCurrentRun(final String runId) throws IOException {
        if (!currentRunId().equals(Optional.of(runId))) {
            throw new IllegalStateException("This prediction uses an older regional outline; it may be reviewed, but cannot be exported as current counts.");
        }
        loadPrediction(findRun(runId));
    }

    private void validateAttachedSource() {
        if (!analysisJob.source().equals(source.snapshot())) {
            throw new IllegalArgumentException("Native section source changed; saved regional job cannot be resumed");
        }
        if (!mapping.identity().equals(provenance.sourceMappingIdentity())) {
            throw new IllegalArgumentException("Source-to-native mapping changed; saved regional job cannot be resumed");
        }
        if (mapping.nativeWidth() < provenance.nativeSectionBounds().maximumXExclusive()
                || mapping.nativeHeight() < provenance.nativeSectionBounds().maximumYExclusive()) {
            throw new IllegalArgumentException("Native section crop is outside the mapped parent source");
        }
    }

    private static void requireHash(final String value, final String name) {
        if (value == null || !value.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Missing or invalid " + name + " SHA-256");
        }
    }

    static CaptureProvenance provenance(final String inputKey,
            final org.atlasalign.application.AlignmentReviewState state,
            final AnalysisJob.SourceContext reviewedSourceContext,
            final SourceCoordinateMapping mapping,
            final SourcePixelReader.Bounds nativeSectionBounds,
            final int hipRegionId, final String hipAcronym, final boolean accepted,
            final SourceImageMetadata nativeMetadata) {
        final var calibration = nativeMetadata.calibration();
        final List<String> scaleReasons = scaleReasons(calibration);
        return new CaptureProvenance(inputKey,
                state.basis().atlas().identitySha256(),
                state.basis().sourceSnapshot().pixelSha256(),
                state.basis().sourceSnapshot().metadata().width(),
                state.basis().sourceSnapshot().metadata().height(),
                reviewedSourceContext, mapping.identity(), mapping.evidence(),
                reviewedSourceContext.parentOffsetX(), reviewedSourceContext.parentOffsetY(),
                nativeSectionBounds, state.contentRevision(), accepted,
                state.content().coronalLevel().zeroBasedAnteriorPosteriorIndex(),
                state.content().atlasPlaneTilt().sagittalDegrees(),
                state.content().atlasPlaneTilt().horizontalDegrees(),
                hipAcronym, hipRegionId,
                scaleReasons.isEmpty() ? ScaleSupport.SUPPORTED : ScaleSupport.UNCERTAIN,
                scaleReasons);
    }

    static List<String> scaleReasons(final CalibrationMetadata calibration) {
        final List<String> reasons = new ArrayList<>();
        if (calibration.pixelWidthStatus() != CalibrationFieldStatus.VALID) reasons.add("Native pixel width is unverified.");
        if (calibration.pixelHeightStatus() != CalibrationFieldStatus.VALID) reasons.add("Native pixel height is unverified.");
        if (calibration.spatialUnitStatus() != CalibrationFieldStatus.VALID) reasons.add("Physical spatial unit is unverified.");
        return List.copyOf(reasons);
    }
}
