package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.io.Opener;
import ij.measure.Calibration;
import ij.process.ShortProcessor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CellsResultsTest {
    @TempDir Path temporary;

    @Test
    void atlasResultsKeepOverlappingRegionsIndependentAndSaveReopenableMasks()
            throws Exception {
        final ImagePlus image = image(10, 10, 2, 3, physicalCalibration());
        try {
            final var before = new ImagePlusSourceImage(image).snapshot();
            final AnalysisJob job = job(image, AnalysisSelection.Mode.STACK_3D,
                    List.of(region("hip-left", 1, 1, 6, 6),
                            region("hip-right", 2, 2, 7, 7)), true);
            final var settings = settings(1, 3, 1, true);
            final var profile = profile(true, 1, 0);
            final var counted = candidate(1, 3.5, 3, 2,
                    CellsEngine.Status.COUNTED, .81,
                    voxels(image, settings, new int[][]{{2, 3, 3}, {2, 4, 3}}));
            final var uncertain = candidate(2, 4, 4, 2,
                    CellsEngine.Status.REVIEW, .5,
                    voxels(image, settings, new int[][]{{2, 4, 4}}));
            final var outside = candidate(3, 9, 9, 2,
                    CellsEngine.Status.UNMARKED, -1,
                    voxels(image, settings, new int[][]{{2, 9, 9}}));
            final List<CellsWorkflow.Edit> edits = List.of(
                    new CellsWorkflow.Edit(counted, CellsWorkflow.Decision.AUTO,
                            false, null),
                    new CellsWorkflow.Edit(uncertain, CellsWorkflow.Decision.UNSURE,
                            false, null),
                    new CellsWorkflow.Edit(outside, CellsWorkflow.Decision.CELL,
                            false, null));

            final List<CellsEngine.Candidate> inScope = CellsResults.inScope(
                    image, job, null, settings,
                    List.of(counted, uncertain, outside), () -> false);
            assertEquals(List.of(1, 2), inScope.stream()
                    .map(CellsEngine.Candidate::id).toList());

            final Path result = CellsResults.write(temporary, image, job, null,
                    settings, profile, edits, new int[]{2}, () -> false);

            assertTrue(Files.isDirectory(result));
            assertTrue(Files.exists(result.resolve("manifest.json")));
            assertEquals(before, new ImagePlusSourceImage(image).snapshot(),
                    "saving overlays and measurements must not change source pixels or metadata");
            final String cellCsv = Files.readString(result.resolve("cells.csv"));
            final String[] cellHeader = csvFields(cellCsv.lines().findFirst().orElseThrow());
            final String firstCell = rowWithId(cellCsv, "1");
            final String[] firstCellFields = csvFields(firstCell);
            assertEquals("AUTO_COUNTED", field(firstCellFields, cellHeader, "review_status"));
            assertEquals("MEASURED_3D_VOLUME", field(firstCellFields, cellHeader, "size_status"));
            assertEquals("2.0", field(firstCellFields, cellHeader, "size_um3"),
                    "two 0.5 × 1 × 2 µm voxels have volume 2 µm³");
            assertEquals("2467.0", field(firstCellFields, cellHeader, "sum_raw_C1"),
                    "marker intensity sum must use unmodified source pixels");
            assertEquals(2, cellCsv.lines().count() - 1,
                    "the candidate outside both ROI masks is omitted");

            final String regionCsv = Files.readString(result.resolve("regions.csv"));
            final String left = rowWithId(regionCsv, "hip-left");
            final String right = rowWithId(regionCsv, "hip-right");
            final String[] regionHeader = csvFields(regionCsv.lines()
                    .findFirst().orElseThrow());
            final String[] leftFields = csvFields(left);
            final String[] rightFields = csvFields(right);
            assertEquals("1", field(leftFields, regionHeader, "counted_cells"));
            assertEquals("1", field(leftFields, regionHeader, "uncertain_cells"));
            assertEquals("2", field(leftFields, regionHeader, "all_candidates"));
            assertEquals("1", field(rightFields, regionHeader, "counted_cells"));
            assertEquals("1", field(rightFields, regionHeader, "uncertain_cells"));
            assertTrue(field(leftFields, regionHeader, "overlapping_roi_ids").contains("hip-right"),
                    "overlap is reported while both ROI summaries remain independent");

            final var manifest = AnalysisFiles.JSON.readTree(
                    result.resolve("manifest.json").toFile()).path("payload");
            final Path markedPath = result.resolve("marked-source.tif");
            final ImagePlus marked = new Opener().openImage(markedPath.toString());
            assertNotNull(marked, "marked source must reopen as TIFF");
            try {
                assertEquals(2, marked.getNChannels());
                assertEquals(3, marked.getNSlices());
                assertEquals(1, marked.getNFrames());
                final Overlay overlay = marked.getOverlay();
                assertNotNull(overlay, "XY and Z overlays must survive TIFF reopen");
                assertTrue(overlay.size() >= 8);
                final int sourceIndex = image.getStackIndex(2, 2, 1);
                final int markedIndex = marked.getStackIndex(2, 2, 1);
                assertEquals(image.getStack().getProcessor(sourceIndex).getf(3, 3),
                        marked.getStack().getProcessor(markedIndex).getf(3, 3),
                        "the marked TIFF keeps exact source intensity pixels beneath its overlay");
                assertTrue(overlay.toArray().length > 0);
            } finally {
                marked.close();
            }

            final var labelRecord = manifest.path("objectLabelMask");
            assertEquals("SAVED_FLOAT32_IDS", labelRecord.path("status").asText());
            final ImagePlus labels = new Opener().openImage(result.resolve(
                    labelRecord.path("path").asText()).toString());
            assertNotNull(labels);
            try {
                final int offsetX = labelRecord.path("sourceOffsetX").asInt();
                final int offsetY = labelRecord.path("sourceOffsetY").asInt();
                assertEquals(1f, labels.getStack().getProcessor(2)
                        .getf(3 - offsetX, 3 - offsetY));
                assertEquals(2f, labels.getStack().getProcessor(2)
                        .getf(4 - offsetX, 4 - offsetY));
            } finally {
                labels.close();
            }

            final var maskRecord = manifest.path("regions").get(0);
            assertEquals("SAVED", maskRecord.path("maskStatus").asText());
            final ImagePlus regionMask = new Opener().openImage(result.resolve(
                    maskRecord.path("maskPath").asText()).toString());
            assertNotNull(regionMask);
            try {
                assertEquals(3, regionMask.getNSlices());
                final int x = 3 - maskRecord.path("sourceOffsetX").asInt();
                final int y = 3 - maskRecord.path("sourceOffsetY").asInt();
                assertEquals(255, regionMask.getStack().getProcessor(2)
                        .getPixelValue(x, y));
            } finally {
                regionMask.close();
            }

            final Path secondResult = CellsResults.write(temporary, image,
                    job, null, settings, profile, edits, new int[]{2}, () -> false);
            assertNotEquals(result, secondResult,
                    "repeat exports must publish to new result folders, never overwrite prior results");
            assertTrue(Files.exists(result.resolve("cells.csv")));
        } finally {
            image.close();
        }
    }

    @Test
    void standaloneRoiUsesImageCalibrationAndDoesNotInventPhysicalUnits()
            throws Exception {
        final Calibration calibration = new Calibration();
        calibration.pixelWidth = 1.0;
        calibration.pixelHeight = 1.0;
        calibration.pixelDepth = 1.0;
        calibration.setUnit("pixel");
        final ImagePlus image = image(8, 8, 1, 1, calibration);
        try {
            final var settings = settings(1, 1, 1, false);
            final Roi roi = new Roi(1, 1, 5, 5);
            final var inside = candidate(10, 2, 2, 1,
                    CellsEngine.Status.UNMARKED, -1,
                    voxels(image, settings, new int[][]{{1, 2, 2}}));
            final var outside = candidate(11, 7, 7, 1,
                    CellsEngine.Status.COUNTED, .9,
                    voxels(image, settings, new int[][]{{1, 7, 7}}));
            assertEquals(List.of(10), CellsResults.inScope(image, null, roi,
                    settings, List.of(inside, outside), () -> false).stream()
                    .map(CellsEngine.Candidate::id).toList());

            final Path result = CellsResults.write(temporary, image, null, roi,
                    settings, profile(false, 1, 0), List.of(
                            new CellsWorkflow.Edit(inside,
                                    CellsWorkflow.Decision.AUTO, false, null),
                            new CellsWorkflow.Edit(outside,
                                    CellsWorkflow.Decision.CELL, false, null)),
                    new int[0], () -> false);
            final String cells = Files.readString(result.resolve("cells.csv"));
            final String[] header = csvFields(cells.lines().findFirst().orElseThrow());
            final String[] cellFields = csvFields(rowWithId(cells, "10"));
            assertEquals("UNKNOWN_XY_PHYSICAL_CALIBRATION",
                    field(cellFields, header, "size_status"));
            assertEquals("", field(cellFields, header, "size_um2"),
                    "pixel units do not produce a fabricated area in µm²");
            assertEquals("1122.0", field(cellFields, header, "mean_raw_C1"),
                    "raw intensity can still be measured with unknown physical calibration");
            final String region = Files.readString(result.resolve("regions.csv"));
            assertTrue(region.contains("COUNTS_MEASURED_PHYSICAL_CALIBRATION_UNAVAILABLE"));
            final String[] fields = csvFields(region.lines().skip(1).findFirst().orElseThrow());
            final String[] regionHeader = csvFields(region.lines().findFirst().orElseThrow());
            assertEquals("0", field(fields, regionHeader, "counted_cells"),
                    "unmarked objects are not automatically counted");
            assertEquals("1", field(fields, regionHeader, "uncertain_cells"),
                    "unmarked objects remain explicitly uncertain");

            final AnalysisJob conflictingJob = job(image,
                    AnalysisSelection.Mode.PLANE_2D,
                    List.of(region("atlas", 1, 1, 6, 6)), false);
            assertThrows(IllegalArgumentException.class, () -> CellsResults.inScope(
                    image, conflictingJob, roi, settings, List.of(inside),
                    () -> false));
            final Roi wrongChannel = new Roi(1, 1, 5, 5);
            wrongChannel.setPosition(2, 0, 0);
            assertThrows(IllegalArgumentException.class, () -> CellsResults.inScope(
                    image, null, wrongChannel, settings, List.of(inside),
                    () -> false),
                    "an explicitly supplied ROI on another channel remains invalid");
            assertEquals(List.of(10, 11), CellsResults.inScope(image, null,
                    null, settings, List.of(inside, outside), () -> false)
                    .stream().map(CellsEngine.Candidate::id).toList(),
                    "with no ROI, both valid centres are measured in the full image field");
        } finally {
            image.close();
        }
    }

    @Test
    void standaloneWithoutRoiUsesWholeFieldRecordsProvenanceAndKeepsCentreClipping()
            throws Exception {
        final ImagePlus image = image(8, 8, 1, 3, physicalCalibration());
        try {
            final var before = new ImagePlusSourceImage(image).snapshot();
            final var settings = settings(1, 3, 1, true);
            final var profile = profile(true, 1, 0);
            final var interior = candidate(21, 2, 2, 2,
                    CellsEngine.Status.COUNTED, .9,
                    voxels(image, settings, new int[][]{{2, 2, 2}}));
            final var edge = candidate(22, 0, 0, 1,
                    CellsEngine.Status.UNMARKED, -1,
                    voxels(image, settings, new int[][]{{1, 0, 0}}));
            final var outsideNearestPixel = candidate(23, 7.5, 7.5, 2,
                    CellsEngine.Status.COUNTED, .9,
                    voxels(image, settings, new int[][]{{2, 7, 7}}));
            final List<CellsEngine.Candidate> inScope = CellsResults.inScope(
                    image, null, null, settings,
                    List.of(interior, edge, outsideNearestPixel), () -> false);
            assertEquals(List.of(21, 22), inScope.stream()
                    .map(CellsEngine.Candidate::id).toList(),
                    "whole-field membership uses the rounded source pixel centre and drops an edge-rounded-out centre");

            final Path result = CellsResults.write(temporary, image, null,
                    null, settings, profile, List.of(
                            new CellsWorkflow.Edit(interior,
                                    CellsWorkflow.Decision.AUTO, false, null),
                            new CellsWorkflow.Edit(edge,
                                    CellsWorkflow.Decision.CELL, false, null),
                            new CellsWorkflow.Edit(outsideNearestPixel,
                                    CellsWorkflow.Decision.AUTO, false, null)),
                    new int[0], () -> false);
            assertEquals(before, new ImagePlusSourceImage(image).snapshot(),
                    "whole-field export must not change source pixels or metadata");

            final var manifest = AnalysisFiles.JSON.readTree(
                    result.resolve("manifest.json").toFile()).path("payload");
            assertEquals("STANDALONE_FULL_IMAGE",
                    manifest.path("scopeKind").asText());
            assertEquals("Entire source XY field across the selected source Z range",
                    manifest.path("scopeDescription").asText());
            assertTrue(manifest.path("standaloneRoi").isNull(),
                    "whole-image provenance must not invent a drawn ROI");
            final var regionRecord = manifest.path("regions").get(0);
            assertEquals("Whole image", regionRecord.path("name").asText());
            assertEquals(0, regionRecord.path("sourceOffsetX").asInt());
            assertEquals(0, regionRecord.path("sourceOffsetY").asInt());
            assertEquals(8, regionRecord.path("width").asInt());
            assertEquals(8, regionRecord.path("height").asInt());
            final ImagePlus mask = new Opener().openImage(result.resolve(
                    regionRecord.path("maskPath").asText()).toString());
            assertNotNull(mask, "the full-field ROI mask must reopen as TIFF");
            try {
                assertEquals(3, mask.getNSlices());
                assertEquals(255, mask.getStack().getProcessor(1)
                        .getPixelValue(7, 7));
                assertEquals(255, mask.getStack().getProcessor(3)
                        .getPixelValue(0, 0));
            } finally {
                mask.close();
            }

            final String cells = Files.readString(result.resolve("cells.csv"));
            assertEquals(2, cells.lines().count() - 1,
                    "only centres belonging to a source pixel in the selected field are exported");
            final String[] header = csvFields(cells.lines().findFirst().orElseThrow());
            final String[] interiorRow = csvFields(rowWithId(cells, "21"));
            assertEquals("MEASURED_3D_VOLUME",
                    field(interiorRow, header, "size_status"));
            assertEquals("1.0", field(interiorRow, header, "size_um3"));
            final String[] edgeRow = csvFields(rowWithId(cells, "22"));
            assertEquals("true", field(edgeRow, header, "clipped"),
                    "a whole-field edge body remains marked as clipped");
            assertEquals("CLIPPED_AT_ACQUISITION_OR_SELECTED_Z_LIMIT",
                    field(edgeRow, header, "size_status"));
            final String regions = Files.readString(result.resolve("regions.csv"));
            final String[] regionHeader = csvFields(regions.lines()
                    .findFirst().orElseThrow());
            final String[] regionFields = csvFields(regions.lines().skip(1)
                    .findFirst().orElseThrow());
            assertEquals("2", field(regionFields, regionHeader, "counted_cells"),
                    "both in-field counted centres, including the explicit edge-cell decision, contribute to the count");
        } finally {
            image.close();
        }
    }

    @Test
    void measuresNativeCalibratedAreaAndRawFluorescenceInOnePlane() throws Exception {
        final ImagePlus image = image(8, 8, 2, 1, physicalCalibration());
        try {
            final var settings = settings(1, 1, 1, false);
            final var body = candidate(12, 3, 3, 1, CellsEngine.Status.COUNTED, .9,
                    voxels(image, settings, new int[][]{{1, 2, 3}, {1, 3, 3}, {1, 4, 3}}));
            final Path output = CellsResults.write(temporary, image, null, null, settings,
                    profile(false, 1, 0), List.of(new CellsWorkflow.Edit(body,
                            CellsWorkflow.Decision.AUTO, false, null)), new int[]{2}, () -> false);
            final String content = Files.readString(output.resolve("cells.csv"));
            final String[] header = csvFields(content.lines().findFirst().orElseThrow());
            final String[] row = csvFields(rowWithId(content, "12"));
            assertEquals("1.5", field(row, header, "size_um2"));
            assertEquals("", field(row, header, "size_um3"));
            assertEquals("1133.0", field(row, header, "mean_raw_C1"));
            assertEquals("6399.0", field(row, header, "sum_raw_C2"));
        } finally {
            image.close();
        }
    }

    @Test
    void clippedBodyKeepsTheManualCountButWithholdsSizeAndIntensity()
            throws Exception {
        final ImagePlus image = image(8, 8, 1, 1, physicalCalibration());
        try {
            final var settings = settings(1, 1, 1, false);
            final Roi roi = new Roi(0, 0, 4, 4);
            final var cell = candidate(7, 0, 1, 1,
                    CellsEngine.Status.UNMARKED, -1,
                    voxels(image, settings, new int[][]{{1, 0, 1}}));
            final Path result = CellsResults.write(temporary, image, null, roi,
                    settings, profile(false, 1, 0), List.of(
                            new CellsWorkflow.Edit(cell,
                                    CellsWorkflow.Decision.CELL, false, null)),
                    new int[0], () -> false);
            final String cells = Files.readString(result.resolve("cells.csv"));
            final String[] header = csvFields(cells.lines().findFirst().orElseThrow());
            final String[] cellFields = csvFields(rowWithId(cells, "7"));
            assertEquals("true", field(cellFields, header, "clipped"));
            assertEquals("CLIPPED_AT_ACQUISITION_OR_SELECTED_Z_LIMIT",
                    field(cellFields, header, "size_status"));
            assertEquals("", field(cellFields, header, "size_um2"),
                    "a clipped body has no reported size");
            assertEquals("", field(cellFields, header, "mean_raw_C1"),
                    "a clipped body has no reported intensity summary");
            final String[] fields = csvFields(Files.readString(
                    result.resolve("regions.csv")).lines().skip(1)
                    .findFirst().orElseThrow());
            final String regions = Files.readString(result.resolve("regions.csv"));
            final String[] regionHeader = csvFields(regions.lines().findFirst().orElseThrow());
            assertEquals("1", field(fields, regionHeader, "counted_cells"),
                    "an explicit reviewer cell decision still counts its centre");
        } finally {
            image.close();
        }
    }

    private static ImagePlus image(int width, int height, int channels,
            int slices, Calibration calibration) {
        final ImageStack stack = new ImageStack(width, height);
        for (int z = 1; z <= slices; z++) {
            for (int channel = 1; channel <= channels; channel++) {
                final short[] pixels = new short[width * height];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        pixels[y * width + x] = (short) (channel * 1000
                                + z * 100 + y * 10 + x);
                    }
                }
                stack.addSlice("C" + channel + " Z" + z,
                        new ShortProcessor(width, height, pixels, null));
            }
        }
        final ImagePlus image = new ImagePlus("cell-result-fixture", stack);
        image.setDimensions(channels, slices, 1);
        image.setOpenAsHyperStack(channels > 1 || slices > 1);
        image.setCalibration(calibration.copy());
        return image;
    }

    private static Calibration physicalCalibration() {
        final Calibration calibration = new Calibration();
        calibration.pixelWidth = 0.5;
        calibration.pixelHeight = 1.0;
        calibration.pixelDepth = 2.0;
        calibration.setUnit("um");
        return calibration;
    }

    private static CellsEngine.Settings settings(int firstZ, int lastZ,
            int channel, boolean threeD) {
        return new CellsEngine.Settings(channel, 0, firstZ, lastZ, 1,
                1.0, 5.0);
    }

    private static CellsWorkflow.Profile profile(boolean threeD,
            int marker, int nuclear) {
        return new CellsWorkflow.Profile("fixture-profile", 1,
                "a".repeat(64), "Fixture profile", "Iba1", threeD,
                marker, nuclear, 1.0, 5.0, false);
    }

    private static AnalysisRoi region(String id, double x1, double y1,
            double x2, double y2) {
        final AnalysisRoi.Part outline = AnalysisFixtures.rectangle(id + "-outline",
                RoiPartOperation.ADD, x1, y1, x2, y2);
        return new AnalysisRoi(id, id, ReviewerRoiSide.UNKNOWN,
                List.of(outline), Map.of(), List.of(), "Cell-result test ROI");
    }

    private static AnalysisJob job(ImagePlus image,
            AnalysisSelection.Mode mode, List<AnalysisRoi> regions,
            boolean verifiedZ) {
        final var snapshot = new ImagePlusSourceImage(image).snapshot();
        final int lastZ = mode == AnalysisSelection.Mode.STACK_3D
                ? image.getNSlices() : 1;
        final var selection = new AnalysisSelection(mode,
                List.of(new AnalysisSelection.Channel(1, "Iba1")), 1,
                lastZ, 1);
        return new AnalysisJob(AnalysisJob.SCHEMA, "cells-result-test",
                "animal-1", "section-1", image.getTitle(), snapshot,
                new AnalysisJob.SourceContext("", "", "", "", "", 0, 0),
                1, 1, true, selection, regions, false, List.of(), "",
                verifiedZ ? "Measured acquisition Z spacing" : "", null);
    }

    private static CellsEngine.Candidate candidate(int id, double x,
            double y, int z, CellsEngine.Status status, double score,
            int[] voxels) {
        return new CellsEngine.Candidate(id, x, y, z, score, status, false,
                voxels, new double[CellsEngine.featureNames().size()]);
    }

    private static int[] voxels(ImagePlus image, CellsEngine.Settings settings,
            int[][] xyz) {
        final List<Integer> indices = new ArrayList<>();
        for (final int[] point : xyz) {
            final int zOffset = point[0] - settings.firstZ();
            indices.add((zOffset * image.getHeight() + point[2])
                    * image.getWidth() + point[1]);
        }
        return indices.stream().mapToInt(Integer::intValue).toArray();
    }

    private static String rowWithId(String csv, String id) {
        return csv.lines().skip(1).filter(line -> line.startsWith("\"" + id + "\","))
                .findFirst().orElseThrow();
    }

    private static String field(String[] values, String[] header, String name) {
        for (int i = 0; i < header.length; i++) {
            if (header[i].equals(name)) return values[i];
        }
        throw new AssertionError("Missing CSV column: " + name);
    }

    private static String[] csvFields(String row) {
        final List<String> fields = new ArrayList<>();
        final StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < row.length(); i++) {
            final char value = row.charAt(i);
            if (quoted) {
                if (value == '"') {
                    if (i + 1 < row.length() && row.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(value);
                }
            } else if (value == ',') {
                fields.add(field.toString());
                field.setLength(0);
            } else if (value == '"' && field.length() == 0) {
                quoted = true;
            } else {
                field.append(value);
            }
        }
        if (quoted) throw new IllegalArgumentException("Unclosed CSV quote");
        fields.add(field.toString());
        return fields.toArray(String[]::new);
    }
}
