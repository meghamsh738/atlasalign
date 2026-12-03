package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import ch.systemsx.cisd.hdf5.HDF5Factory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.plugin.source.RegionalCountMappingFixtures;
import org.atlasalign.plugin.source.SourceCoordinateMapping;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RegionalCountJobPersistenceTest {
    @TempDir Path temporary;

    @Test
    void completedPredictionReviewAndExportResumeWithBothCoordinateSpacesAndExactSideMasks()
            throws Exception {
        final Scenario scenario = scenario(true, "supported-scale");
        scenario.job().save(scenario.sectionDirectory());

        scenario.job().runDetection(scenario.predictionDirectory(), () -> false,
                (stage, fraction) -> { });
        assertFalse(scenario.job().savePending());
        final String runId = scenario.job().currentRunId().orElseThrow();
        final RegionalCountService service = new RegionalCountService();
        final RegionalCountJob resumed = service.reopen(scenario.sectionDirectory(),
                scenario.inputKey(), scenario.source(), scenario.mapping());
        assertEquals(RegionalCountJob.Status.PREDICTION_SAVED, resumed.status());

        final DetectionReview review = resumed.openReview(runId);
        assertEquals(List.of("1", "2", "3"),
                review.snapshot().objects().stream().map(DetectionReview.ObjectEdit::id).toList());
        review.acceptInterior();
        review.move("3", 52.25, 12.25, 2);
        review.finish();

        // A failed save keeps the edit in memory. Once the folder is available
        // again, save() retries the same review instead of dropping it.
        final Path unavailableDirectory = scenario.sectionDirectory()
                .resolveSibling("section-temporarily-unavailable");
        Files.move(scenario.sectionDirectory(), unavailableDirectory);
        Files.createFile(scenario.sectionDirectory());
        assertThrows(IOException.class, () -> resumed.saveReview(runId, review));
        assertTrue(resumed.savePending());
        Files.delete(scenario.sectionDirectory());
        Files.move(unavailableDirectory, scenario.sectionDirectory());
        resumed.save(scenario.sectionDirectory());
        assertFalse(resumed.savePending());

        final RegionalCountJob reviewed = service.reopen(scenario.sectionDirectory(),
                scenario.inputKey(), scenario.source(), scenario.mapping());
        final DetectionReview restored = reviewed.openReview(runId);
        assertTrue(restored.snapshot().complete());
        assertEquals(3, restored.snapshot().objects().stream()
                .filter(object -> object.decision() == DetectionReview.Decision.ACCEPTED)
                .count());
        assertEquals(52.25, restored.snapshot().objects().stream()
                .filter(object -> object.id().equals("3"))
                .findFirst().orElseThrow().x());

        final Path exportParent = Files.createDirectory(temporary.resolve("exports"));
        final var exported = reviewed.exportReviewed(runId, restored, exportParent,
                () -> false, (stage, fraction) -> { });
        assertEquals(RegionalCountJob.Status.EXPORTED, reviewed.status());
        assertTrue(Files.isRegularFile(exported.directory().resolve("object-centres.csv")));

        final List<String> centreRows = Files.readAllLines(
                exported.directory().resolve("object-centres.csv"));
        assertTrue(centreRows.get(0).contains("source_x,source_y,source_z,native_parent_x,native_parent_y"));
        final String movedCell = centreRows.stream()
                .filter(row -> row.startsWith("\"3\","))
                .findFirst().orElseThrow();
        assertTrue(movedCell.contains("\"52.25\",\"12.25\",\"2.0\",\"72.25\",\"32.25\""),
                "source coordinates stay section-local; original-slide coordinates add the verified native crop origin");
        final var manifest = AnalysisFiles.JSON.readTree(
                exported.directory().resolve("manifest.json").toFile());
        final var coordinateMap = manifest.path("regionalCount").path("coordinateMapping");
        assertEquals(10, coordinateMap.path("reviewedSectionParentOffset").path("x").asInt());
        assertEquals(20, coordinateMap.path("nativeSectionParentBounds").path("minimumX").asInt());
        assertTrue(coordinateMap.path("identity").asText().contains("scale=2.0000000000000000,2.0000000000000000"));

        final List<String> regionRows = Files.readAllLines(exported.directory().resolve("regions.csv"));
        assertEquals(1, count(regionRows, "hip-left"),
                "the accepted object in the subtraction hole must not enter the left count");
        assertEquals(1, count(regionRows, "hip-right"),
                "the accepted right-side object remains in its own region");

        final List<AnalysisRoi> edited = new ArrayList<>(reviewed.analysisJob().regions());
        edited.set(0, moveFirstVertex(edited.get(0), 11.0, 10.0));
        reviewed.replaceOutlines(reviewed.analysisJob().roiRevision(), edited);
        assertEquals(RegionalCountJob.Status.STALE, reviewed.status());
        final RegionalCountJob afterOutlineEdit = service.reopen(scenario.sectionDirectory(),
                scenario.inputKey(), scenario.source(), scenario.mapping());
        assertEquals(RegionalCountJob.Status.STALE, afterOutlineEdit.status());
        final DetectionReview priorReview = afterOutlineEdit.openReview(runId);
        assertTrue(priorReview.snapshot().complete());
        assertEquals(52.25, priorReview.snapshot().objects().stream()
                .filter(object -> object.id().equals("3"))
                .findFirst().orElseThrow().x(),
                "editing an outline must preserve the earlier detection and reviewer decisions");
    }

    @Test
    void unknownPhysicalScaleRetainsCountsAndOmitsDensity() throws Exception {
        final Scenario scenario = scenario(false, "unknown-scale");
        assertFalse(scenario.job().densityAvailable());
        assertEquals(3, scenario.job().provenance().scaleReasons().size());
        scenario.job().save(scenario.sectionDirectory());
        scenario.job().runDetection(scenario.predictionDirectory(), () -> false,
                (stage, fraction) -> { });
        final String runId = scenario.job().currentRunId().orElseThrow();
        final RegionalCountJob resumed = new RegionalCountService().reopen(
                scenario.sectionDirectory(), scenario.inputKey(), scenario.source(),
                scenario.mapping());
        final DetectionReview review = resumed.openReview(runId);
        review.acceptInterior();
        review.finish();
        resumed.saveReview(runId, review);
        final Path exportParent = Files.createDirectory(temporary.resolve("unknown-exports"));
        final var exported = resumed.exportReviewed(runId, review, exportParent,
                () -> false, (stage, fraction) -> { });
        final List<String> regionRows = Files.readAllLines(exported.directory().resolve("regions.csv"));
        assertEquals(1, count(regionRows, "hip-left"));
        assertEquals(1, count(regionRows, "hip-right"));
        final String left = regionRows.stream().filter(row -> row.contains("\"hip-left\"")).findFirst().orElseThrow();
        assertEquals("", left.split(",", -1)[10].replace("\"", ""),
                "objects per area stays empty when the microscope scale is unknown");
        final var manifest = AnalysisFiles.JSON.readTree(
                exported.directory().resolve("manifest.json").toFile());
        assertEquals("UNCERTAIN", manifest.path("regionalCount")
                .path("densitySupport").path("status").asText());
        assertFalse(manifest.path("regionalCount").path("densitySupport")
                .path("physicalDensityExported").asBoolean());
    }

    @Test
    void savedEmptySideBlocksDetectionReviewAndExportButCanBeRepaired() throws Exception {
        final Scenario scenario = scenario(true, "empty-side");
        scenario.job().save(scenario.sectionDirectory());
        scenario.job().runDetection(scenario.predictionDirectory(), () -> false,
                (stage, fraction) -> { });
        final String runId = scenario.job().currentRunId().orElseThrow();
        final DetectionReview review = scenario.job().openReview(runId);
        review.acceptInterior();
        review.finish();
        scenario.job().saveReview(runId, review);

        final List<AnalysisRoi> emptyRegions = new ArrayList<>(scenario.job().analysisJob().regions());
        emptyRegions.set(1, withOutline(emptyRegions.get(1), List.of(
                AnalysisFixtures.rectangle("right-outer", RoiPartOperation.ADD,
                        50.1, 10.1, 50.2, 10.2))));
        final AnalysisJob emptyJob = withRegions(scenario.job().analysisJob(), emptyRegions);

        // New capture/edit paths reject an empty side. A pre-existing file may
        // still contain one, so it remains openable for repair.
        final IllegalArgumentException editError = assertThrows(IllegalArgumentException.class,
                () -> scenario.job().replaceOutlines(
                        scenario.job().analysisJob().roiRevision(), emptyRegions));
        assertTrue(editError.getMessage().contains("visible image right"));

        final RegionalCountJob legacyEmpty = new RegionalCountJob(emptyJob,
                scenario.job().preset(), scenario.job().sides(),
                scenario.job().provenance(), scenario.job().snapshot().runs(),
                scenario.source(), scenario.mapping(), scenario.sectionDirectory());
        legacyEmpty.save(scenario.sectionDirectory());
        final RegionalCountJob reopened = new RegionalCountService().reopen(
                scenario.sectionDirectory(), scenario.inputKey(), scenario.source(),
                scenario.mapping());
        final IOException reviewError = assertThrows(IOException.class,
                () -> reopened.openReview(runId));
        assertTrue(reviewError.getMessage().contains("visible image right"));
        assertTrue(reviewError.getMessage().contains("no native pixels"));

        final Path exportParent = Files.createDirectory(temporary.resolve("empty-side-exports"));
        final IOException exportError = assertThrows(IOException.class,
                () -> reopened.exportReviewed(runId, review, exportParent,
                        () -> false, (stage, fraction) -> { }));
        assertTrue(exportError.getMessage().contains("visible image right"));
        final IOException detectionError = assertThrows(IOException.class,
                () -> reopened.runDetection(scenario.predictionDirectory(),
                        () -> false, (stage, fraction) -> { }));
        assertTrue(detectionError.getMessage().contains("visible image right"));

        final List<AnalysisRoi> repaired = new ArrayList<>(reopened.analysisJob().regions());
        repaired.set(1, withOutline(repaired.get(1), List.of(
                AnalysisFixtures.rectangle("right-outer", RoiPartOperation.ADD,
                        50, 10, 51, 11))));
        reopened.replaceOutlines(reopened.analysisJob().roiRevision(), repaired);
        assertEquals(RegionalCountJob.Status.STALE, reopened.status());
        assertTrue(reopened.openReview(runId).snapshot().complete(),
                "after the empty mask is repaired, the older saved review remains readable");
    }

    private Scenario scenario(final boolean calibrated, final String suffix) throws Exception {
        final AnalysisFixtures.Source measuredPixels = new AnalysisFixtures.Source();
        final SourcePixelReader source = calibrated ? measuredPixels : withoutSpatialCalibration(measuredPixels);
        final SourceCoordinateMapping mapping = RegionalCountMappingFixtures.scaleTwoPyramid();
        final SourcePixelReader.Bounds nativeBounds = mapping.toNativeBounds(
                new SourcePixelReader.Bounds(10, 10, 40, 35));
        assertEquals(new SourcePixelReader.Bounds(20, 20, 80, 70), nativeBounds);
        final AnalysisJob job = analysisJob(source, suffix, nativeBounds);
        final DetectionPreset preset = preset(job);
        final String key = (calibrated ? "a" : "b").repeat(64);
        final var reasons = RegionalCountJob.scaleReasons(job.source().metadata().calibration());
        final var provenance = new RegionalCountJob.CaptureProvenance(key,
                "c".repeat(64), "d".repeat(64), 100, 90,
                new AnalysisJob.SourceContext("reviewed-slide.ome.tif", "0", "1",
                        "reviewed slide", "e".repeat(64), 10, 10),
                mapping.identity(), mapping.evidence(), 10, 10, nativeBounds,
                8, false, 240, 0, 0, "HIP", 1009,
                reasons.isEmpty() ? RegionalCountJob.ScaleSupport.SUPPORTED
                        : RegionalCountJob.ScaleSupport.UNCERTAIN,
                reasons);
        final List<RegionalCountSide> sides = List.of(
                new RegionalCountSide("hip-left", RegionalCountSide.VisibleSide.IMAGE_LEFT,
                        AtlasSide.LEFT, ReviewerRoiSide.LEFT, 1009, "HIP", "Hippocampus"),
                new RegionalCountSide("hip-right", RegionalCountSide.VisibleSide.IMAGE_RIGHT,
                        AtlasSide.RIGHT, ReviewerRoiSide.RIGHT, 1009, "HIP", "Hippocampus"));
        final Path section = Files.createDirectory(temporary.resolve("section-" + suffix));
        final Path predictions = Files.createDirectory(temporary.resolve("predictions-" + suffix));
        final LocalIlastik.Runner runner = fixtureRunner(job);
        final RegionalCountJob regional = new RegionalCountJob(job, preset, sides,
                provenance, List.of(), source, mapping, section, runner);
        return new Scenario(regional, source, mapping, section, predictions, key);
    }

    private static AnalysisJob analysisJob(final SourcePixelReader source,
            final String suffix, final SourcePixelReader.Bounds nativeBounds) {
        final var channels = List.of(new AnalysisSelection.Channel(3, "blue"),
                new AnalysisSelection.Channel(1, "red"));
        final var selection = new AnalysisSelection(AnalysisSelection.Mode.PLANE_2D,
                channels, 3, 3, 2);
        final AnalysisRoi left = new AnalysisRoi("hip-left", "Left HIP",
                ReviewerRoiSide.LEFT,
                List.of(AnalysisFixtures.rectangle("left-outer", RoiPartOperation.ADD,
                        10, 10, 20, 20)), java.util.Map.of(),
                List.of(AnalysisFixtures.rectangle("left-hole", RoiPartOperation.SUBTRACT,
                        14, 14, 17, 17)), "Synthetic left-side mask with a hole");
        final AnalysisRoi right = new AnalysisRoi("hip-right", "Right HIP",
                ReviewerRoiSide.RIGHT,
                List.of(AnalysisFixtures.rectangle("right-outer", RoiPartOperation.ADD,
                        50, 10, 60, 20)), java.util.Map.of(), List.of(),
                "Synthetic right-side mask");
        return new AnalysisJob(AnalysisJob.SCHEMA, "regional-" + suffix,
                "mouse-1", "section-1", "synthetic native section",
                source.snapshot(), new AnalysisJob.SourceContext("slide.ome.tif", "0", "0",
                        "whole slide", "f".repeat(64), nativeBounds.minimumX(), nativeBounds.minimumY()),
                8, 0, false, selection, List.of(left, right), false, List.of(), "", "");
    }

    private DetectionPreset preset(final AnalysisJob job) throws Exception {
        final Path pixel = model("pixel-" + job.jobId() + ".ilp", IlastikModelChecks.PIXEL);
        final Path objects = model("objects-" + job.jobId() + ".ilp", IlastikModelChecks.OBJECTS);
        return new DetectionPreset(DetectionPreset.SCHEMA, "regional-count regression",
                IlastikProcessFixture.javaExecutable(), DetectionPreset.Model.capture(pixel), DetectionPreset.Model.capture(objects),
                job.selection().mode(), job.selection().channels(),
                job.source().metadata().calibration(), job.source().metadata().bitDepth(),
                1, .5, 1, 1024, 2, 64, "Synthetic regression acquisition");
    }

    private Path model(final String filename, final String workflow) throws Exception {
        final Path path = temporary.resolve(filename);
        try (var hdf = HDF5Factory.open(path.toFile())) {
            hdf.string().write("/workflowName", workflow);
        }
        return path;
    }

    private static LocalIlastik.Runner fixtureRunner(final AnalysisJob job) {
        final SourcePixelReader.Bounds crop = AnalysisService.bounds(job);
        return (args, settings, log, cancelled) -> {
            final Path input = Path.of(args.stream()
                    .filter(argument -> argument.startsWith("--raw_data="))
                    .findFirst().orElseThrow().split("=", 2)[1]);
            final NumericNpy.Array raw = NumericNpy.read(input, 1024 * 1024 * 8);
            final int[] shape = raw.shape();
            final int width = shape[shape.length - 2];
            final int height = shape[shape.length - 3];
            final int planes = shape.length == 4 ? shape[0] : 1;
            final int pixels = Math.multiplyExact(Math.multiplyExact(width, height), planes);
            final boolean labels = args.contains("--export_source=Object Identities");
            shape[shape.length - 1] = labels ? 1 : 2;
            final Path output = Path.of(args.stream()
                    .filter(argument -> argument.startsWith("--output_filename_format="))
                    .findFirst().orElseThrow().split("=", 2)[1]);
            if (labels) {
                final ByteBuffer values = ByteBuffer.allocate(pixels * Integer.BYTES)
                        .order(ByteOrder.LITTLE_ENDIAN);
                putIdentity(values, crop, width, 12, 12, 1);
                putIdentity(values, crop, width, 15, 15, 2);
                putIdentity(values, crop, width, 52, 12, 3);
                try (var stream = Files.newOutputStream(output)) {
                    NumericNpy.header(stream, "<u4", shape);
                    stream.write(values.array());
                }
            } else {
                final ByteBuffer values = ByteBuffer.allocate(pixels * 2 * Float.BYTES)
                        .order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < pixels; i++) values.putFloat(.9f).putFloat(.1f);
                try (var stream = Files.newOutputStream(output)) {
                    NumericNpy.header(stream, "<f4", shape);
                    stream.write(values.array());
                }
            }
            Files.writeString(log, "Synthetic saved prediction for the regional-count persistence test.");
        };
    }

    private static void putIdentity(final ByteBuffer values,
            final SourcePixelReader.Bounds crop, final int width,
            final int sourceX, final int sourceY, final int id) {
        final int index = (sourceY - crop.minimumY()) * width + sourceX - crop.minimumX();
        values.putInt(index * Integer.BYTES, id);
    }

    private static SourcePixelReader withoutSpatialCalibration(
            final AnalysisFixtures.Source delegate) {
        final var original = delegate.snapshot();
        final var metadata = original.metadata();
        final var unknown = new CalibrationMetadata(Double.NaN, Double.NaN,
                Double.NaN, metadata.calibration().frameInterval(), "",
                metadata.calibration().timeUnit());
        final var uncalibratedMetadata = new SourceImageMetadata(metadata.width(),
                metadata.height(), metadata.channels(), metadata.slices(),
                metadata.frames(), metadata.bitDepth(), metadata.channelLabels(),
                metadata.stackPlaneLabels(), unknown);
        final var snapshot = new SourceImageSnapshot(uncalibratedMetadata,
                original.pixelSha256());
        return new SourcePixelReader() {
            @Override public SourceImageSnapshot snapshot() { return snapshot; }
            @Override public PixelBlock readPlane(final int channel, final int slice,
                    final int frame, final Bounds bounds) {
                return delegate.readPlane(channel, slice, frame, bounds);
            }
        };
    }

    private static AnalysisRoi moveFirstVertex(final AnalysisRoi roi,
            final double x, final double y) {
        final AnalysisRoi.Part first = roi.outline().get(0);
        final List<AnalysisRoi.Vertex> vertices = new ArrayList<>(first.vertices());
        final AnalysisRoi.Vertex old = vertices.get(0);
        vertices.set(0, new AnalysisRoi.Vertex(old.id(), x, y));
        final List<AnalysisRoi.Part> parts = new ArrayList<>(roi.outline());
        parts.set(0, new AnalysisRoi.Part(first.id(), first.operation(), vertices));
        return new AnalysisRoi(roi.id(), roi.name(), roi.side(), parts,
                roi.perSliceOutlines(), roi.exclusions(), roi.guideDescription());
    }

    private static AnalysisRoi withOutline(final AnalysisRoi roi,
            final List<AnalysisRoi.Part> outline) {
        return new AnalysisRoi(roi.id(), roi.name(), roi.side(), outline,
                roi.perSliceOutlines(), roi.exclusions(), roi.guideDescription());
    }

    private static AnalysisJob withRegions(final AnalysisJob job,
            final List<AnalysisRoi> regions) {
        return new AnalysisJob(job.schema(), job.jobId(), job.animalId(),
                job.sectionId(), job.sourceTitle(), job.source(), job.sourceContext(),
                job.alignmentRevision(), job.roiRevision(), job.alignmentAccepted(),
                job.selection(), regions, job.objectsProvided(), job.objects(),
                job.objectProvenance(), job.zSpacingEvidence(), job.planeContext());
    }

    private static long count(final List<String> rows, final String roiId) {
        final String row = rows.stream().filter(line -> line.startsWith("\"mouse-1\",\"section-1\",\"" + roiId + "\","))
                .findFirst().orElseThrow();
        return Long.parseLong(row.split(",", -1)[7].replace("\"", ""));
    }

    private record Scenario(RegionalCountJob job, SourcePixelReader source,
            SourceCoordinateMapping mapping, Path sectionDirectory,
            Path predictionDirectory, String inputKey) { }
}
