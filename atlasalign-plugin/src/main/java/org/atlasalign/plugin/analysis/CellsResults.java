package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.ImageRoi;
import ij.gui.Overlay;
import ij.gui.OvalRoi;
import ij.gui.Roi;
import ij.io.FileSaver;
import ij.measure.Calibration;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import java.awt.Color;
import java.awt.Rectangle;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;
import org.atlasalign.application.analysis.RegionalMeasurements.Region;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.core.CalibrationFieldStatus;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.io.imagej.ImagePlusSourceImage;

/** Saves reviewed cell results, source-space masks, and a marked copy atomically. */
public final class CellsResults {
    private static final long MAX_LABEL_MASK_BYTES = 512L * 1024 * 1024;

    private CellsResults() { }

    private enum ReviewState { COUNTED, UNCERTAIN, REJECTED }

    private record Scope(List<Region> regions, String kind, String description,
            boolean atlasJob, boolean hasParentCoordinates, int parentOffsetX,
            int parentOffsetY, String standaloneRoiName) { }

    private record CellRow(CellsWorkflow.Edit edit, CellsEngine.Candidate cell,
            ReviewState reviewState, String reviewStatus, int[] body,
            boolean clipped, String maskStatus, long bodyVoxels,
            Double sizeUm2, Double sizeUm3, String sizeStatus,
            Map<Integer, Intensity> intensities, List<String> regionIds) { }

    private record Intensity(Double mean, Double sum) { }

    private record RegionFile(String regionId, String name, String side,
            String maskPath, int sourceOffsetX, int sourceOffsetY,
            int width, int height, String maskStatus) { }

    private record LabelMaskFile(String path, int sourceOffsetX,
            int sourceOffsetY, int firstZ, int width, int height,
            List<Integer> omittedCellIds, String status) { }

    private record RegionSummary(Region region, RegionalMeasurements.Result counted,
            RegionalMeasurements.Result uncertain, RegionalMeasurements.Result rejected,
            RegionalMeasurements.Result all, String status) { }

    private record ChannelRecord(int sourceChannel, String sourceLabel) { }

    private record StandaloneRoiRecord(String name, int boundsX, int boundsY,
            int boundsWidth, int boundsHeight, int cPosition, int zPosition,
            int tPosition, boolean extrudedAcrossZ) { }

    private record Manifest(String schema, String createdAtUtc,
            String sourceTitle, SourceImageSnapshot source,
            String scopeKind, String scopeDescription, String jobId,
            String animalId, String sectionId, AnalysisJob analysisJob,
            StandaloneRoiRecord standaloneRoi, CellsWorkflow.Profile profile,
            CellsEngine.Settings settings, int[] additionalMeasurementChannels,
            List<ChannelRecord> exportedSourceChannels,
            List<RegionFile> regions, LabelMaskFile objectLabelMask,
            String zSpacingEvidence, String zCalibrationStatus,
            Map<String, String> artifactSha256) { }

    /**
     * Writes one unique result folder for a captured AtlasAlign job or one
     * standalone ImageJ ROI.  The source image is read-only throughout.
     */
    static Path write(Path parent, ImagePlus image, AnalysisJob job,
            Roi standaloneRoi, CellsEngine.Settings settings,
            CellsWorkflow.Profile profile, List<CellsWorkflow.Edit> entries,
            int[] channels, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(entries, "entries");
        Objects.requireNonNull(channels, "channels");
        Objects.requireNonNull(cancelled, "cancelled");
        final Path outputParent = parent.toAbsolutePath().normalize();
        if (!Files.isDirectory(outputParent) || !Files.isWritable(outputParent)) {
            throw new IOException("Choose an existing writable results folder");
        }

        final SourceImageSnapshot sourceBefore = snapshot(image);
        final Scope scope = scope(image, job, standaloneRoi, settings, cancelled);
        validateProfileAndChannels(image, settings, profile, channels);
        if (job != null && !sourceBefore.equals(job.source())) {
            throw new IOException("The open image no longer matches the captured AtlasAlign source; refresh the analysis input");
        }
        final CalibrationMetadata measurementCalibration =
                measurementCalibration(job, sourceBefore);
        final List<CellRow> cells = cellRows(image, settings, entries,
                scope, channels, measurementCalibration, cancelled);
        final List<RegionSummary> summaries = summaries(scope.regions(), cells,
                settings.firstZ() < settings.lastZ(), measurementCalibration,
                cancelled);

        final Path staging = Files.createTempDirectory(outputParent,
                ".cells-pending-");
        boolean published = false;
        try {
            checkCancelled(cancelled);
            writeCellsCsv(staging.resolve("cells.csv"), cells, scope,
                    settings, profile, channels);
            writeRegionsCsv(staging.resolve("regions.csv"), summaries, cells, exportedChannels(image, settings, channels),
                    settings.firstZ() < settings.lastZ());

            final List<RegionFile> regionFiles = writeRegionMasks(staging,
                    summaries, sourceBefore.metadata().calibration(),
                    settings, cancelled);
            final LabelMaskFile labelMask = writeObjectLabels(staging, cells,
                    image, settings, sourceBefore.metadata().calibration(),
                    cancelled);
            final List<ChannelRecord> exportedChannels = exportedChannels(image,
                    settings, channels);
            writeMarkedImage(staging.resolve("marked-source.tif"), image,
                    scope.regions(), cells, settings, exportedChannels,
                    cancelled);
            checkCancelled(cancelled);

            final SourceImageSnapshot sourceAfter = snapshot(image);
            if (!sourceBefore.equals(sourceAfter)) {
                throw new IOException("The source image changed while cell results were being saved; no result folder was published");
            }
            final Map<String, String> hashes = hashesBeforeManifest(staging,
                    cancelled);
            final String jobId = job == null ? "" : job.jobId();
            final String animalId = job == null ? "" : job.animalId();
            final String sectionId = job == null ? image.getTitle() : job.sectionId();
            final StandaloneRoiRecord roiRecord = job == null
                    && standaloneRoi != null
                    ? standaloneRecord(standaloneRoi) : null;
            final String zEvidence = job == null
                    ? "ImagePlus calibration metadata"
                    : job.zSpacingEvidence();
            final String zStatus = settings.firstZ() == settings.lastZ()
                    ? "NOT_APPLICABLE_2D"
                    : job != null && !job.hasVerifiedZSpacing()
                        ? "UNVERIFIED_FOR_ATLAS_JOB"
                        : sourceBefore.metadata().calibration().pixelDepthStatus().name();
            final var manifest = new Manifest("atlasalign-cells-results-v1",
                    Instant.now().toString(), image.getTitle(), sourceBefore,
                    scope.kind(), scope.description(), jobId, animalId,
                    sectionId, job, roiRecord, profile, settings,
                    channels.clone(), exportedChannels, regionFiles, labelMask,
                    zEvidence, zStatus, hashes);
            AnalysisFiles.save(staging.resolve("manifest.json"),
                    "atlasalign-cells-results-envelope-v1", manifest);
            checkCancelled(cancelled);

            final String base = safeName(sectionId.isBlank()
                    ? image.getTitle() : sectionId);
            final Path target = outputParent.resolve("cells-" + base + "-"
                    + UUID.randomUUID());
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException error) {
                throw new IOException("The results folder does not support atomic publication; no partial results were published", error);
            }
            published = true;
            return target;
        } finally {
            if (!published) AnalysisFiles.deleteOwnedTemporary(staging);
        }
    }

    /** Returns only cells whose source-space centre falls inside the active mask. */
    static List<CellsEngine.Candidate> inScope(ImagePlus image,
            AnalysisJob job, Roi standaloneRoi,
            CellsEngine.Settings settings,
            List<CellsEngine.Candidate> candidates,
            BooleanSupplier cancelled) {
        Objects.requireNonNull(candidates, "candidates");
        final Scope scope = scope(image, job, standaloneRoi, settings,
                cancelled);
        final List<CellsEngine.Candidate> result = new ArrayList<>();
        final Set<Integer> ids = new HashSet<>();
        final List<List<BitSet>> masks = scope.regions().stream()
                .map(Region::masks).toList();
        for (int regionIndex = 0; regionIndex < scope.regions().size(); regionIndex++) {
            final Region region = scope.regions().get(regionIndex);
            if (masks.get(regionIndex).stream().anyMatch(mask -> mask.length()
                    > region.bounds().pixelCount())) {
                throw new IllegalArgumentException("A region mask exceeds its declared source bounds");
            }
        }
        for (final CellsEngine.Candidate candidate : candidates) {
            checkCancelled(cancelled);
            Objects.requireNonNull(candidate, "candidate");
            if (!ids.add(candidate.id())) {
                throw new IllegalArgumentException("Candidate IDs must be unique");
            }
            validateCentre(candidate, image, settings);
            final double sourceZ = candidate.centreZ() - 1.0;
            if (containsAny(scope.regions(), masks, candidate.x(),
                    candidate.y(), sourceZ)) {
                result.add(candidate);
            }
        }
        return List.copyOf(result);
    }

    private static Scope scope(ImagePlus image, AnalysisJob job, Roi roi,
            CellsEngine.Settings settings, BooleanSupplier cancelled) {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(cancelled, "cancelled");
        validateSettingsAgainstImage(image, settings);
        if (job != null) {
            if (roi != null) {
                throw new IllegalArgumentException("Choose either the captured AtlasAlign ROIs or one standalone ImageJ ROI, not both");
            }
            final var metadata = job.source().metadata();
            if (metadata.width() != image.getWidth()
                    || metadata.height() != image.getHeight()
                    || metadata.channels() != image.getNChannels()
                    || metadata.slices() != image.getNSlices()
                    || metadata.frames() != image.getNFrames()) {
                throw new IllegalArgumentException("The AtlasAlign job dimensions do not match the open image");
            }
            final AnalysisSelection selection = job.selection();
            if (selection.firstSlice() != settings.firstZ()
                    || selection.lastSlice() != settings.lastZ()
                    || selection.frame() != settings.frame()) {
                throw new IllegalArgumentException("Cell analysis Z and frame must match the captured AtlasAlign input");
            }
            if (job.regions().isEmpty()) {
                throw new IllegalArgumentException("The captured AtlasAlign job has no finished ROI masks");
            }
            final var masks = RegionalCountMeasurements.rasterize(job,
                    cancelled).regions();
            final boolean hasParent = !job.sourceContext().parentTitle().isBlank()
                    || !job.sourceContext().parentPixelSha256().isBlank();
            return new Scope(masks, "ATLASALIGN_ANALYSIS_JOB",
                    "Captured section ROIs; masks are evaluated independently",
                    true, hasParent, job.sourceContext().parentOffsetX(),
                    job.sourceContext().parentOffsetY(), "");
        }
        if (roi == null) {
            final SourcePixelReader.Bounds bounds = new SourcePixelReader.Bounds(
                    0, 0, image.getWidth(), image.getHeight());
            final int pixelCount = bounds.pixelCount();
            final List<BitSet> planes = new ArrayList<>();
            for (int z = settings.firstZ(); z <= settings.lastZ(); z++) {
                checkCancelled(cancelled);
                final BitSet mask = new BitSet(pixelCount);
                mask.set(0, pixelCount);
                planes.add(mask);
            }
            final Region region = new Region("whole-image", "Whole image",
                    "UNKNOWN", bounds, settings.firstZ(), planes);
            final String description = settings.firstZ() == settings.lastZ()
                    ? "Entire source XY field on the selected source Z plane"
                    : "Entire source XY field across the selected source Z range";
            return new Scope(List.of(region), "STANDALONE_FULL_IMAGE",
                    description, false, false, 0, 0, "");
        }
        final Roi copy = cloneAndValidateRoi(roi, image, settings);
        final Rectangle roiBounds = copy.getBounds();
        final int left = Math.max(0, roiBounds.x);
        final int top = Math.max(0, roiBounds.y);
        final int right = Math.min(image.getWidth(),
                roiBounds.x + roiBounds.width);
        final int bottom = Math.min(image.getHeight(),
                roiBounds.y + roiBounds.height);
        final SourcePixelReader.Bounds bounds = right > left && bottom > top
                ? new SourcePixelReader.Bounds(left, top, right - left,
                        bottom - top)
                : new SourcePixelReader.Bounds(0, 0, 1, 1);
        final BitSet mask = new BitSet(bounds.pixelCount());
        if (right > left && bottom > top) {
            for (int y = top; y < bottom; y++) {
                checkCancelled(cancelled);
                for (int x = left; x < right; x++) {
                    if (copy.contains(x, y)) {
                        mask.set((y - top) * bounds.width() + x - left);
                    }
                }
            }
        }
        final List<BitSet> planes = new ArrayList<>();
        for (int z = settings.firstZ(); z <= settings.lastZ(); z++) {
            planes.add((BitSet) mask.clone());
        }
        final String name = copy.getName() == null || copy.getName().isBlank()
                ? "Standalone ROI" : copy.getName();
        final Region region = new Region("standalone-roi", name, "UNKNOWN",
                bounds, settings.firstZ(), planes);
        final String description = settings.firstZ() == settings.lastZ()
                ? "Cloned ImageJ ROI on one selected source plane"
                : "Cloned 2D ImageJ ROI extruded across the explicitly selected source Z range";
        return new Scope(List.of(region), "STANDALONE_IMAGEJ_ROI",
                description, false, false, 0, 0, name);
    }

    private static Roi cloneAndValidateRoi(Roi roi, ImagePlus image,
            CellsEngine.Settings settings) {
        final Roi copy;
        try {
            copy = (Roi) roi.clone();
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("The selected ImageJ ROI could not be cloned", error);
        }
        if (!copy.isArea() || copy.getBounds().width <= 0
                || copy.getBounds().height <= 0) {
            throw new IllegalArgumentException("Choose a finished area ROI, not a point or line selection");
        }
        final int channel = copy.getCPosition();
        final int z = copy.getZPosition();
        final int frame = copy.getTPosition();
        if (channel > 0 && channel != settings.markerChannel()) {
            throw new IllegalArgumentException("The ROI is attached to a different channel than the marker model");
        }
        if (frame > 0 && frame != settings.frame()) {
            throw new IllegalArgumentException("The ROI is attached to a different frame than the selected analysis");
        }
        if (z > 0 && (settings.firstZ() != settings.lastZ()
                || z != settings.firstZ())) {
            throw new IllegalArgumentException("A Z-positioned 2D ROI cannot define a 3D region; clear its position or select its matching single plane");
        }
        final int genericPosition = copy.getPosition();
        if (genericPosition > 0 && channel == 0 && z == 0 && frame == 0) {
            final boolean exactSinglePlane = image.getNChannels() == 1
                    && image.getNFrames() == 1
                    && settings.firstZ() == settings.lastZ()
                    && genericPosition == settings.firstZ();
            if (!exactSinglePlane) {
                throw new IllegalArgumentException("The ROI has a stack position that cannot be matched unambiguously to this analysis");
            }
        }
        return copy;
    }

    private static void validateSettingsAgainstImage(ImagePlus image,
            CellsEngine.Settings settings) {
        if (image.getBitDepth() != 8 && image.getBitDepth() != 16
                && image.getBitDepth() != 32) {
            throw new IllegalArgumentException("Cell measurements require an 8-bit, 16-bit, or 32-bit grayscale image");
        }
        if (settings.firstZ() < 1 || settings.lastZ() < settings.firstZ()
                || settings.lastZ() > image.getNSlices()) {
            throw new IllegalArgumentException("Selected source Z range is outside the open image");
        }
        if (settings.frame() < 1 || settings.frame() > image.getNFrames()) {
            throw new IllegalArgumentException("Selected frame is outside the open image");
        }
        if (settings.markerChannel() < 1
                || settings.markerChannel() > image.getNChannels()
                || settings.nuclearChannel() < 0
                || settings.nuclearChannel() > image.getNChannels()) {
            throw new IllegalArgumentException("Model channels are outside the open image");
        }
    }

    private static void validateProfileAndChannels(ImagePlus image,
            CellsEngine.Settings settings, CellsWorkflow.Profile profile,
            int[] additionalChannels) {
        validateSettingsAgainstImage(image, settings);
        if (profile.markerChannel() != settings.markerChannel()
                || profile.nuclearChannel() != settings.nuclearChannel()) {
            throw new IllegalArgumentException("The model profile and cell settings use different detector channels");
        }
        final boolean stack3d = settings.firstZ() < settings.lastZ();
        if (profile.threeD() != stack3d) {
            throw new IllegalArgumentException("Choose a model profile that matches the selected 2D plane or 3D Z stack");
        }
        final Set<Integer> seen = new HashSet<>();
        for (final int channel : additionalChannels) {
            if (channel < 1 || channel > image.getNChannels()) {
                throw new IllegalArgumentException("An additional measurement channel is outside the open image");
            }
            if (!seen.add(channel)) {
                throw new IllegalArgumentException("Additional measurement channels must be unique");
            }
        }
    }

    private static List<CellRow> cellRows(ImagePlus image,
            CellsEngine.Settings settings,
            List<CellsWorkflow.Edit> entries, Scope scope, int[] channels,
            CalibrationMetadata calibration, BooleanSupplier cancelled) {
        final List<CellsEngine.Candidate> candidates = entries.stream()
                .map(CellsWorkflow.Edit::cell).toList();
        final Set<Integer> entryIds = new HashSet<>();
        final Map<Integer,List<String>> memberships = new HashMap<>();
        final List<List<BitSet>> masks = scope.regions().stream()
                .map(Region::masks).toList();
        for (final CellsEngine.Candidate candidate : candidates) {
            if (!entryIds.add(candidate.id())) {
                throw new IllegalArgumentException("Each cell may appear only once in the saved review");
            }
            validateCentre(candidate, image, settings);
            List<String> regionIds = new ArrayList<>();
            for (int i = 0; i < scope.regions().size(); i++) {
                Region region = scope.regions().get(i);
                if (contains(region, masks.get(i), candidate.x(), candidate.y(), candidate.centreZ() - 1))
                    regionIds.add(region.id());
            }
            if (!regionIds.isEmpty()) memberships.put(candidate.id(), List.copyOf(regionIds));
        }
        final Map<Integer, ImageProcessor> processors = new HashMap<>();
        final List<CellRow> result = new ArrayList<>();
        for (final CellsWorkflow.Edit edit : entries) {
            checkCancelled(cancelled);
            final CellsEngine.Candidate cell = edit.cell();
            List<String> regionIds = memberships.get(cell.id());
            if (regionIds == null) continue;
            final ReviewState state = reviewState(edit);
            final int[] body = edit.skipBody() ? new int[0]
                    : edit.body() == null ? cell.voxels() : edit.body().clone();
            final String maskStatus;
            final boolean bodyValid;
            if (edit.skipBody()) {
                maskStatus = "MASK_SKIPPED_BY_REVIEWER";
                bodyValid = false;
            } else if (cell.bodyNeedsReview() && edit.body() == null) {
                maskStatus = "BODY_EXTENT_REQUIRES_REVIEW";
                bodyValid = false;
            } else if (body.length == 0) {
                maskStatus = "NO_BODY_MASK";
                bodyValid = false;
            } else if (!validBody(body, image.getWidth(), image.getHeight(),
                    settings, cancelled)) {
                maskStatus = "UNSOUND_BODY_MASK";
                bodyValid = false;
            } else {
                maskStatus = edit.body() == null
                        ? "ENGINE_BODY_MASK" : "REVIEWER_BODY_MASK";
                bodyValid = true;
            }
            final boolean clipped = cell.clipped()
                    || bodyValid && touchesLimit(body, image.getWidth(),
                            image.getHeight(), settings, cancelled);
            final String sizeStatus;
            final long voxelCount = bodyValid ? body.length : 0L;
            final Double areaUm2;
            final Double volumeUm3;
            final Map<Integer, Intensity> intensities;
            if (!bodyValid) {
                areaUm2 = null;
                volumeUm3 = null;
                intensities = Map.of();
                sizeStatus = maskStatus;
            } else if (clipped) {
                areaUm2 = null;
                volumeUm3 = null;
                intensities = Map.of();
                sizeStatus = "CLIPPED_AT_ACQUISITION_OR_SELECTED_Z_LIMIT";
            } else {
                final double scale = micrometersPerUnit(calibration);
                final double xyUm2 = scale > 0
                        && calibration.pixelWidthStatus() == CalibrationFieldStatus.VALID
                        && calibration.pixelHeightStatus() == CalibrationFieldStatus.VALID
                        ? calibration.pixelWidth() * scale
                            * calibration.pixelHeight() * scale : Double.NaN;
                final double xyzUm3 = xyUm2 > 0
                        && calibration.pixelDepthStatus() == CalibrationFieldStatus.VALID
                        ? xyUm2 * calibration.pixelDepth() * scale : Double.NaN;
                if (settings.firstZ() == settings.lastZ()) {
                    areaUm2 = Double.isFinite(xyUm2) && xyUm2 > 0
                            ? voxelCount * xyUm2 : null;
                    volumeUm3 = null;
                    sizeStatus = areaUm2 == null
                            ? "UNKNOWN_XY_PHYSICAL_CALIBRATION" : "MEASURED_2D_AREA";
                } else {
                    areaUm2 = null;
                    volumeUm3 = Double.isFinite(xyzUm3) && xyzUm3 > 0
                            ? voxelCount * xyzUm3 : null;
                    sizeStatus = volumeUm3 == null
                            ? "UNKNOWN_OR_UNVERIFIED_3D_CALIBRATION" : "MEASURED_3D_VOLUME";
                }
                intensities = intensities(image, settings, body, channels,
                        processors, cancelled);
            }
            result.add(new CellRow(edit, cell, state, reviewStatus(edit), body,
                    clipped, maskStatus, voxelCount, areaUm2, volumeUm3,
                    sizeStatus, intensities, regionIds));
        }
        return List.copyOf(result);
    }

    private static ReviewState reviewState(CellsWorkflow.Edit edit) {
        return switch (edit.decision()) {
            case CELL -> ReviewState.COUNTED;
            case REJECT -> ReviewState.REJECTED;
            case UNSURE -> ReviewState.UNCERTAIN;
            case AUTO -> switch (edit.cell().status()) {
                case COUNTED -> ReviewState.COUNTED;
                case REJECTED -> ReviewState.REJECTED;
                case REVIEW, UNMARKED -> ReviewState.UNCERTAIN;
            };
        };
    }

    private static String reviewStatus(CellsWorkflow.Edit edit) {
        if (edit.decision() != CellsWorkflow.Decision.AUTO) {
            return edit.decision().name();
        }
        return switch (edit.cell().status()) {
            case COUNTED -> "AUTO_COUNTED";
            case REJECTED -> "AUTO_REJECTED";
            case REVIEW -> "AUTO_REVIEW";
            case UNMARKED -> "UNMARKED_NOT_AUTO_COUNTED";
        };
    }

    private static boolean validBody(int[] voxels, int width, int height,
            CellsEngine.Settings settings, BooleanSupplier cancelled) {
        final long plane = (long) width * height;
        final long total = plane * (settings.lastZ() - settings.firstZ() + 1L);
        final Set<Integer> unique = new HashSet<>();
        for (int i = 0; i < voxels.length; i++) {
            if ((i & 4095) == 0) checkCancelled(cancelled);
            final int voxel = voxels[i];
            if (voxel < 0 || voxel >= total || !unique.add(voxel)) return false;
        }
        return true;
    }

    private static boolean touchesLimit(int[] voxels, int width, int height,
            CellsEngine.Settings settings, BooleanSupplier cancelled) {
        final int planeSize = Math.multiplyExact(width, height);
        final boolean stack3d = settings.firstZ() < settings.lastZ();
        for (int i = 0; i < voxels.length; i++) {
            if ((i & 4095) == 0) checkCancelled(cancelled);
            final int voxel = voxels[i];
            final int zOffset = voxel / planeSize;
            final int xy = voxel - zOffset * planeSize;
            final int x = xy % width;
            final int y = xy / width;
            if (x == 0 || x == width - 1 || y == 0 || y == height - 1
                    || stack3d && (zOffset == 0
                            || zOffset == settings.lastZ() - settings.firstZ())) {
                return true;
            }
        }
        return false;
    }

    private static Map<Integer, Intensity> intensities(ImagePlus image,
            CellsEngine.Settings settings, int[] voxels, int[] additional,
            Map<Integer, ImageProcessor> processors,
            BooleanSupplier cancelled) {
        final LinkedHashSet<Integer> channels = new LinkedHashSet<>();
        channels.add(settings.markerChannel());
        if (settings.nuclearChannel() > 0) channels.add(settings.nuclearChannel());
        for (final int channel : additional) channels.add(channel);
        final Map<Integer, Intensity> result = new LinkedHashMap<>();
        final int planeSize = Math.multiplyExact(image.getWidth(), image.getHeight());
        for (final int channel : channels) {
            double sum = 0;
            boolean finite = true;
            for (int i = 0; i < voxels.length; i++) {
                if ((i & 4095) == 0) checkCancelled(cancelled);
                final int voxel = voxels[i];
                final int z = settings.firstZ() + voxel / planeSize;
                final int xy = voxel % planeSize;
                final int x = xy % image.getWidth();
                final int y = xy / image.getWidth();
                final int stackIndex = image.getStackIndex(channel, z,
                        settings.frame());
                final ImageProcessor processor = processors.computeIfAbsent(
                        stackIndex, image.getStack()::getProcessor);
                final double value = processor.getf(x, y);
                if (!Double.isFinite(value)) {
                    finite = false;
                    break;
                }
                sum += value;
            }
            result.put(channel, finite && voxels.length > 0
                    ? new Intensity(sum / voxels.length, sum)
                    : new Intensity(null, null));
        }
        return Map.copyOf(result);
    }

    private static List<RegionSummary> summaries(List<Region> regions,
            List<CellRow> cells, boolean stack3d,
            CalibrationMetadata calibration, BooleanSupplier cancelled) {
        final Map<String, RegionalMeasurements.Result> counted = measure(regions,
                cells.stream().filter(row -> row.reviewState() == ReviewState.COUNTED)
                        .toList(), stack3d, calibration, cancelled);
        final Map<String, RegionalMeasurements.Result> uncertain = measure(regions,
                cells.stream().filter(row -> row.reviewState() == ReviewState.UNCERTAIN)
                        .toList(), stack3d, calibration, cancelled);
        final Map<String, RegionalMeasurements.Result> rejected = measure(regions,
                cells.stream().filter(row -> row.reviewState() == ReviewState.REJECTED)
                        .toList(), stack3d, calibration, cancelled);
        final Map<String, RegionalMeasurements.Result> all = measure(regions,
                cells, stack3d, calibration, cancelled);
        final List<RegionSummary> result = new ArrayList<>();
        for (final Region region : regions) {
            checkCancelled(cancelled);
            final var count = counted.get(region.id());
            final var uncertainty = uncertain.get(region.id());
            final var reject = rejected.get(region.id());
            final var total = all.get(region.id());
            final boolean empty = total.sampleCount() == 0;
            final String status = empty ? "EMPTY_MASK_COUNTS_UNAVAILABLE"
                    : stack3d && calibration.pixelDepthStatus()
                        != CalibrationFieldStatus.VALID
                            ? "COUNTS_MEASURED_Z_CALIBRATION_UNAVAILABLE"
                            : total.areaMm2() == null && !stack3d
                                || total.volumeMm3() == null && stack3d
                                    ? "COUNTS_MEASURED_PHYSICAL_CALIBRATION_UNAVAILABLE"
                                    : "MEASURED";
            result.add(new RegionSummary(region, count, uncertainty, reject,
                    total, status));
        }
        return List.copyOf(result);
    }

    private static Map<String, RegionalMeasurements.Result> measure(
            List<Region> regions, List<CellRow> cells, boolean stack3d,
            CalibrationMetadata calibration, BooleanSupplier cancelled) {
        final List<ObjectCentre> centres = cells.stream().map(row ->
                new ObjectCentre(Integer.toString(row.cell().id()), row.cell().x(),
                        row.cell().y(), row.cell().centreZ() - 1.0)).toList();
        final List<RegionalMeasurements.Result> measured = RegionalMeasurements.measure(
                regions, stack3d, calibration, java.util.Optional.of(centres),
                cancelled);
        final Map<String, RegionalMeasurements.Result> byId = new LinkedHashMap<>();
        for (final var value : measured) byId.put(value.regionId(), value);
        return byId;
    }

    private static void writeCellsCsv(Path path, List<CellRow> cells,
            Scope scope, CellsEngine.Settings settings,
            CellsWorkflow.Profile profile, int[] additionalChannels)
            throws IOException {
        final LinkedHashSet<Integer> channels = new LinkedHashSet<>();
        channels.add(settings.markerChannel());
        if (settings.nuclearChannel() > 0) channels.add(settings.nuclearChannel());
        for (final int channel : additionalChannels) channels.add(channel);
        final List<String> header = new ArrayList<>(List.of("cell_id",
                "model_score_raw", "candidate_status", "review_decision", "review_status",
                "source_x_local_px", "source_y_local_px",
                "source_z_center_1based", "source_z_plane_1based",
                "parent_x_px", "parent_y_px", "clipped", "body_voxels",
                "body_mask_status", "size_um2", "size_um3",
                "size_status"));
        for (final int channel : channels) {
            header.add("mean_raw_C" + channel);
            header.add("sum_raw_C" + channel);
        }
        header.add("roi_ids");
        try (BufferedWriter writer = Files.newBufferedWriter(path,
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            writeCsvRow(writer, header);
            for (final CellRow row : cells) {
                final var cell = row.cell();
                final List<Object> fields = new ArrayList<>(Arrays.asList(
                        cell.id(), cell.score(), cell.status().name(),
                        row.edit().decision().name(),
                        row.reviewStatus(), cell.x(), cell.y(), cell.centreZ(),
                        cell.z(), scope.hasParentCoordinates()
                                ? cell.x() + scope.parentOffsetX() : "",
                        scope.hasParentCoordinates()
                                ? cell.y() + scope.parentOffsetY() : "",
                        row.clipped(), row.bodyVoxels(), row.maskStatus(),
                        row.sizeUm2(), row.sizeUm3(), row.sizeStatus()));
                for (final int channel : channels) {
                    final Intensity intensity = row.intensities().get(channel);
                    fields.add(intensity == null ? null : intensity.mean());
                    fields.add(intensity == null ? null : intensity.sum());
                }
                fields.add(String.join(";", row.regionIds()));
                writeCsvRow(writer, fields);
            }
        }
    }

    private static void writeRegionsCsv(Path path,
            List<RegionSummary> summaries, List<CellRow> cells, List<ChannelRecord> channels, boolean stack3d)
            throws IOException {
        final List<String> header = new ArrayList<>(List.of("roi_id", "region", "side",
                "mask_pixels", "counted_cells", "uncertain_cells",
                "rejected_candidates", "all_candidates", "area_mm2",
                "volume_mm3", "counted_cells_per_mm2",
                "counted_cells_per_mm3", "overlapping_roi_ids",
                "measurement_status", "counted_cells_with_size"));
        for (ChannelRecord channel : channels) header.add("counted_cells_with_intensity_C" + channel.sourceChannel());
        try (BufferedWriter writer = Files.newBufferedWriter(path,
                StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            writeCsvRow(writer, header);
            for (final RegionSummary summary : summaries) {
                final boolean empty = summary.status().startsWith("EMPTY_MASK");
                final var all = summary.all();
                final List<Object> fields = new ArrayList<>(Arrays.asList(summary.region().id(),
                        summary.region().name(), summary.region().side(),
                        empty ? "" : all.sampleCount(),
                        empty ? "" : summary.counted().objectCount(),
                        empty ? "" : summary.uncertain().objectCount(),
                        empty ? "" : summary.rejected().objectCount(),
                        empty ? "" : all.objectCount(),
                        empty ? "" : all.areaMm2(),
                        empty ? "" : all.volumeMm3(),
                        empty || stack3d ? "" : summary.counted().objectsPerMm2(),
                        empty || !stack3d ? "" : summary.counted().objectsPerMm3(),
                        String.join(";", all.overlappingRegionIds()),
                        summary.status()));
                var contributors = cells.stream().filter(row -> row.reviewState() == ReviewState.COUNTED
                        && row.regionIds().contains(summary.region().id())).toList();
                fields.add(empty ? "" : contributors.stream().filter(row -> row.sizeUm2() != null || row.sizeUm3() != null).count());
                for (ChannelRecord channel : channels) {
                    long count = contributors.stream().map(row -> row.intensities().get(channel.sourceChannel()))
                            .filter(value -> value != null && value.mean() != null).count();
                    fields.add(empty ? "" : count);
                }
                writeCsvRow(writer, fields);
            }
        }
    }

    private static List<RegionFile> writeRegionMasks(Path folder,
            List<RegionSummary> summaries, CalibrationMetadata calibration,
            CellsEngine.Settings settings, BooleanSupplier cancelled)
            throws IOException {
        final List<RegionFile> files = new ArrayList<>();
        for (final RegionSummary summary : summaries) {
            checkCancelled(cancelled);
            final Region region = summary.region();
            final Crop crop = tightMaskBounds(region);
            if (crop == null) {
                files.add(new RegionFile(region.id(), region.name(), region.side(),
                        "", region.bounds().minimumX(), region.bounds().minimumY(),
                        0, 0, "EMPTY_MASK"));
                continue;
            }
            final ImageStack stack = new ImageStack(crop.width(), crop.height());
            final List<BitSet> masks = region.masks();
            for (int z = 0; z < masks.size(); z++) {
                checkCancelled(cancelled);
                final byte[] pixels = new byte[Math.multiplyExact(crop.width(),
                        crop.height())];
                final BitSet mask = masks.get(z);
                for (int bit = mask.nextSetBit(0); bit >= 0;
                        bit = mask.nextSetBit(bit + 1)) {
                    final int sourceX = region.bounds().minimumX()
                            + bit % region.bounds().width();
                    final int sourceY = region.bounds().minimumY()
                            + bit / region.bounds().width();
                    pixels[(sourceY - crop.y()) * crop.width()
                            + sourceX - crop.x()] = (byte) 255;
                }
                final int sourceZ = region.firstSlice() + z;
                stack.addSlice("Source Z " + sourceZ,
                        new ByteProcessor(crop.width(), crop.height(), pixels));
            }
            final String filename = "region-mask-" + safeName(region.id())
                    + "-" + shortHash(region.id()) + ".tif";
            final ImagePlus maskImage = new ImagePlus(region.name() + " mask", stack);
            maskImage.setDimensions(1, masks.size(), 1);
            maskImage.setCalibration(calibrationCopy(calibration));
            if (!saveTiff(maskImage, folder.resolve(filename))) {
                throw new IOException("Could not save the regional mask for "
                        + region.name());
            }
            maskImage.flush();
            files.add(new RegionFile(region.id(), region.name(), region.side(),
                    filename, crop.x(), crop.y(), crop.width(), crop.height(),
                    summary.status().startsWith("EMPTY_MASK") ? "EMPTY_MASK" : "SAVED"));
        }
        return List.copyOf(files);
    }

    private record Crop(int x, int y, int width, int height) { }

    private static Crop tightMaskBounds(Region region) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (final BitSet mask : region.masks()) {
            for (int bit = mask.nextSetBit(0); bit >= 0;
                    bit = mask.nextSetBit(bit + 1)) {
                final int x = region.bounds().minimumX()
                        + bit % region.bounds().width();
                final int y = region.bounds().minimumY()
                        + bit / region.bounds().width();
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
        }
        return minX == Integer.MAX_VALUE ? null
                : new Crop(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static LabelMaskFile writeObjectLabels(Path folder,
            List<CellRow> cells, ImagePlus image,
            CellsEngine.Settings settings, CalibrationMetadata calibration,
            BooleanSupplier cancelled) throws IOException {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        final List<Integer> omitted = new ArrayList<>();
        final List<CellRow> labelable = new ArrayList<>();
        for (final CellRow row : cells) {
            checkCancelled(cancelled);
            if (row.body().length == 0 || !validBody(row.body(), image.getWidth(),
                    image.getHeight(), settings, cancelled)
                    || row.cell().id() > 16_777_216) {
                omitted.add(row.cell().id());
                continue;
            }
            labelable.add(row);
            for (final int voxel : row.body()) {
                final int xy = voxel % (image.getWidth() * image.getHeight());
                final int x = xy % image.getWidth();
                final int y = xy / image.getWidth();
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
        }
        if (labelable.isEmpty()) {
            return new LabelMaskFile("", 0, 0, settings.firstZ(), 0, 0,
                    List.copyOf(omitted), "NO_VALID_OBJECT_MASKS");
        }
        final int cropWidth = maxX - minX + 1;
        final int cropHeight = maxY - minY + 1;
        final int planeCount = settings.lastZ() - settings.firstZ() + 1;
        final long bytes = Math.multiplyExact(Math.multiplyExact(
                (long) cropWidth * cropHeight, planeCount), 4L);
        if (bytes > MAX_LABEL_MASK_BYTES) {
            labelable.forEach(row -> omitted.add(row.cell().id()));
            return new LabelMaskFile("", minX, minY, settings.firstZ(),
                    cropWidth, cropHeight, List.copyOf(omitted),
                    "SKIPPED_512_MIB_LIMIT");
        }
        final int planeSize = Math.multiplyExact(cropWidth, cropHeight);
        final float[][] data = new float[planeCount][planeSize];
        for (final CellRow row : labelable) {
            checkCancelled(cancelled);
            for (final int voxel : row.body()) {
                final int sourceZOffset = voxel / (image.getWidth()
                        * image.getHeight());
                final int sourceXY = voxel % (image.getWidth()
                        * image.getHeight());
                final int x = sourceXY % image.getWidth();
                final int y = sourceXY / image.getWidth();
                final int targetIndex = (y - minY) * cropWidth + x - minX;
                final float previous = data[sourceZOffset][targetIndex];
                if (previous != 0 && previous != row.cell().id()) {
                    return new LabelMaskFile("", minX, minY,
                            settings.firstZ(), cropWidth, cropHeight,
                            List.copyOf(cells.stream().map(c -> c.cell().id()).toList()),
                            "OMITTED_OVERLAPPING_OBJECT_MASKS");
                }
                data[sourceZOffset][targetIndex] = row.cell().id();
            }
        }
        final ImageStack stack = new ImageStack(cropWidth, cropHeight);
        for (int z = 0; z < planeCount; z++) {
            checkCancelled(cancelled);
            stack.addSlice("Source Z " + (settings.firstZ() + z),
                    new FloatProcessor(cropWidth, cropHeight, data[z]));
        }
        final ImagePlus labelImage = new ImagePlus("Object labels", stack);
        labelImage.setDimensions(1, planeCount, 1);
        labelImage.setCalibration(calibrationCopy(calibration));
        final String filename = "object-labels.tif";
        if (!saveTiff(labelImage, folder.resolve(filename))) {
            labelImage.flush();
            throw new IOException("Could not save the per-object label mask");
        }
        labelImage.flush();
        return new LabelMaskFile(filename, minX, minY, settings.firstZ(),
                cropWidth, cropHeight, List.copyOf(omitted), "SAVED_FLOAT32_IDS");
    }

    private static void writeMarkedImage(Path path, ImagePlus source,
            List<Region> regions, List<CellRow> cells,
            CellsEngine.Settings settings, List<ChannelRecord> channels,
            BooleanSupplier cancelled) throws IOException {
        final ImageStack stack = new ImageStack(source.getWidth(),
                source.getHeight());
        for (int z = settings.firstZ(); z <= settings.lastZ(); z++) {
            for (final ChannelRecord channel : channels) {
                checkCancelled(cancelled);
                final int index = source.getStackIndex(channel.sourceChannel(),
                        z, settings.frame());
                final ImageProcessor copy = source.getStack()
                        .getProcessor(index).duplicate();
                stack.addSlice("C" + channel.sourceChannel() + " Z" + z,
                        copy);
            }
        }
        final ImagePlus marked = new ImagePlus(source.getTitle()
                + " · cell review", stack);
        marked.setDimensions(channels.size(),
                settings.lastZ() - settings.firstZ() + 1, 1);
        marked.setOpenAsHyperStack(channels.size() > 1
                || settings.firstZ() < settings.lastZ());
        final Calibration sourceCalibration = source.getCalibration().copy();
        marked.setCalibration(sourceCalibration);
        final Overlay overlay = new Overlay();
        for (final Region region : regions) {
            final List<BitSet> masks = region.masks();
            for (int index = 0; index < masks.size(); index++) {
                checkCancelled(cancelled);
                final BitSet mask = masks.get(index);
                if (mask.isEmpty()) continue;
                final int width = region.bounds().width();
                final int height = region.bounds().height();
                final int[] rgb = new int[Math.multiplyExact(width, height)];
                for (int bit = mask.nextSetBit(0); bit >= 0;
                        bit = mask.nextSetBit(bit + 1)) rgb[bit] = 0x00FF55;
                final ImageRoi maskOverlay = new ImageRoi(
                        region.bounds().minimumX(), region.bounds().minimumY(),
                        new ColorProcessor(width, height, rgb));
                maskOverlay.setZeroTransparent(true);
                maskOverlay.setOpacity(0.22);
                maskOverlay.setPosition(0,
                        region.firstSlice() + index - settings.firstZ() + 1,
                        1);
                overlay.add(maskOverlay);
            }
        }
        for (final CellRow row : cells) {
            final CellsEngine.Candidate cell = row.cell();
            final Color color = switch (row.reviewState()) {
                case COUNTED -> new Color(40, 255, 100);
                case UNCERTAIN -> Color.YELLOW;
                case REJECTED -> Color.RED;
            };
            final double radius = Math.max(2.0,
                    Math.min(7.0, settings.minDiameterMicrons() > 0 ? 3.0 : 2.0));
            final OvalRoi centre = new OvalRoi(cell.x() - radius,
                    cell.y() - radius, radius * 2.0, radius * 2.0);
            centre.setStrokeColor(color);
            centre.setStrokeWidth(1.5);
            centre.setName("cell-" + cell.id() + "-" + row.reviewStatus()
                    + "-source-Z" + cell.z());
            centre.setPosition(0, cell.z() - settings.firstZ() + 1, 1);
            overlay.add(centre);
        }
        marked.setOverlay(overlay);
        if (!saveTiff(marked, path)) {
            marked.flush();
            throw new IOException("Could not save the marked source TIFF");
        }
        marked.flush();
    }

    private static List<ChannelRecord> exportedChannels(ImagePlus image,
            CellsEngine.Settings settings, int[] additionalChannels) {
        final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
        selected.add(settings.markerChannel());
        if (settings.nuclearChannel() > 0) selected.add(settings.nuclearChannel());
        for (final int channel : additionalChannels) selected.add(channel);
        final var snapshot = snapshot(image);
        return selected.stream().map(channel -> new ChannelRecord(channel,
                snapshot.metadata().channelLabels().get(channel - 1))).toList();
    }

    private static boolean saveTiff(ImagePlus image, Path path) {
        final FileSaver saver = new FileSaver(image);
        return image.getStackSize() > 1 ? saver.saveAsTiffStack(path.toString())
                : saver.saveAsTiff(path.toString());
    }

    private static Calibration calibrationCopy(CalibrationMetadata metadata) {
        final Calibration calibration = new Calibration();
        calibration.pixelWidth = metadata.pixelWidth();
        calibration.pixelHeight = metadata.pixelHeight();
        calibration.pixelDepth = metadata.pixelDepth();
        calibration.frameInterval = metadata.frameInterval();
        calibration.setUnit(metadata.spatialUnit());
        calibration.setTimeUnit(metadata.timeUnit());
        return calibration;
    }

    private static CalibrationMetadata measurementCalibration(AnalysisJob job,
            SourceImageSnapshot snapshot) {
        return job == null ? snapshot.metadata().calibration()
                : job.measurementCalibration();
    }

    private static double micrometersPerUnit(CalibrationMetadata calibration) {
        if (calibration == null || calibration.spatialUnitStatus()
                != CalibrationFieldStatus.VALID) return Double.NaN;
        return switch (calibration.canonicalSpatialUnit().orElseThrow()) {
            case "m" -> 1_000_000.0;
            case "cm" -> 10_000.0;
            case "mm" -> 1_000.0;
            case "\u00b5m" -> 1.0;
            case "nm" -> 1e-3;
            case "pm" -> 1e-6;
            case "fm" -> 1e-9;
            case "\u00c5" -> 1e-4;
            case "in" -> 25_400.0;
            case "ft" -> 304_800.0;
            default -> Double.NaN;
        };
    }

    private static SourceImageSnapshot snapshot(ImagePlus image) {
        return new ImagePlusSourceImage(image).snapshot();
    }

    private static StandaloneRoiRecord standaloneRecord(Roi roi) {
        final Rectangle bounds = roi.getBounds();
        return new StandaloneRoiRecord(roi.getName() == null ? "" : roi.getName(),
                bounds.x, bounds.y, bounds.width, bounds.height,
                roi.getCPosition(), roi.getZPosition(), roi.getTPosition(),
                roi.getZPosition() == 0);
    }

    private static boolean containsAny(List<Region> regions,
            List<List<BitSet>> masks, double sourceX, double sourceY,
            double sourceZZeroBased) {
        for (int i = 0; i < regions.size(); i++) {
            if (contains(regions.get(i), masks.get(i), sourceX, sourceY,
                    sourceZZeroBased)) return true;
        }
        return false;
    }

    private static boolean contains(Region region, List<BitSet> masks,
            double sourceX, double sourceY, double sourceZZeroBased) {
        final SourcePixelReader.Bounds bounds = region.bounds();
        final double nearestX = Math.floor(sourceX + 0.5);
        final double nearestY = Math.floor(sourceY + 0.5);
        final double nearestZ = Math.floor(sourceZZeroBased + 0.5);
        final double firstZ = region.firstSlice() - 1.0;
        if (nearestX < bounds.minimumX()
                || nearestX >= bounds.maximumXExclusive()
                || nearestY < bounds.minimumY()
                || nearestY >= bounds.maximumYExclusive()
                || nearestZ < firstZ
                || nearestZ >= firstZ + masks.size()) return false;
        final int localX = (int) nearestX - bounds.minimumX();
        final int localY = (int) nearestY - bounds.minimumY();
        final int slice = (int) (nearestZ - firstZ);
        return masks.get(slice).get(localY * bounds.width() + localX);
    }

    private static void validateCentre(CellsEngine.Candidate candidate,
            ImagePlus image, CellsEngine.Settings settings) {
        if (!Double.isFinite(candidate.x()) || !Double.isFinite(candidate.y())
                || !Double.isFinite(candidate.centreZ())
                || candidate.id() <= 0
                || candidate.x() < 0 || candidate.x() >= image.getWidth()
                || candidate.y() < 0 || candidate.y() >= image.getHeight()
                || candidate.centreZ() < settings.firstZ()
                || candidate.centreZ() > settings.lastZ()
                || candidate.z() < settings.firstZ()
                || candidate.z() > settings.lastZ()) {
            throw new IllegalArgumentException("A candidate has an invalid source-space centre or Z plane");
        }
    }

    private static Map<String, String> hashesBeforeManifest(Path folder,
            BooleanSupplier cancelled) throws IOException {
        final Map<String, String> hashes = new java.util.TreeMap<>();
        try (var paths = Files.walk(folder)) {
            for (final Path path : paths.filter(Files::isRegularFile).toList()) {
                checkCancelled(cancelled);
                hashes.put(folder.relativize(path).toString().replace('\\', '/'),
                        AnalysisFiles.sha256(path));
            }
        }
        return Map.copyOf(hashes);
    }

    private static void writeCsvRow(BufferedWriter writer, List<?> values)
            throws IOException {
        final List<String> fields = values.stream()
                .map(AnalysisFiles::csv).toList();
        writer.write(String.join(",", fields));
        writer.newLine();
    }

    private static String safeName(String value) {
        final String safe = Objects.requireNonNullElse(value, "cells")
                .replaceAll("[^A-Za-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        return safe.isBlank() ? "cells" : safe.substring(0,
                Math.min(safe.length(), 60));
    }

    private static String shortHash(String value) {
        try {
            final byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            final StringBuilder result = new StringBuilder();
            for (int i = 0; i < 4; i++) result.append(String.format(Locale.ROOT,
                    "%02x", digest[i] & 0xff));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("Java runtime has no SHA-256 provider", error);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Cell result export cancelled");
        }
    }
}
