package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CancellationException;
import loci.formats.ImageReader;
import loci.formats.MetadataTools;
import ome.units.UNITS;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.roi.RoiPartOperation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisServiceTest {
    @TempDir Path temporary;
    @Test void exactFortyPlaneSourceExportsRequestedThirtyTwoPlanesAndChannelOrder() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "stack", AnalysisSelection.Mode.STACK_3D);
        final var result = new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { });
        assertEquals(source.identity, source.snapshot());
        assertEquals(512, result.regions().get(0).sampleCount()); assertEquals(1, result.regions().get(0).objectCount());
        assertEquals(512 * .5 * .75 * 2 / 1e9, result.regions().get(0).volumeMm3(), 1e-20);
        assertNull(result.regions().get(0).areaMm2());
        final var metadata = MetadataTools.createOMEXMLMetadata();
        try (ImageReader reader = new ImageReader()) {
            reader.setMetadataStore(metadata); reader.setId(result.directory().resolve("input.ome.tif").toString());
            assertEquals(32, reader.getSizeZ()); assertEquals(2, reader.getSizeC()); assertEquals(1, reader.getSizeT());
            assertEquals("blue", metadata.getChannelName(0, 0)); assertEquals("red", metadata.getChannelName(0, 1));
            assertEquals(.5, metadata.getPixelsPhysicalSizeX(0).value(UNITS.MICROMETER).doubleValue());
            assertEquals(.75, metadata.getPixelsPhysicalSizeY(0).value(UNITS.MICROMETER).doubleValue());
            assertEquals(2, metadata.getPixelsPhysicalSizeZ(0).value(UNITS.MICROMETER).doubleValue());
            assertEquals(4, metadata.getPlanePositionZ(0, 0).value(UNITS.MICROMETER).doubleValue());
            assertEquals(3, metadata.getPlaneDeltaT(0, 0).value(UNITS.SECOND).doubleValue());
            final var bounds = AnalysisService.bounds(job);
            for (int z = 0; z < 32; z++) for (int c = 0; c < 2; c++) {
                final byte[] pixels = reader.openBytes(reader.getIndex(z, c, 0));
                for (int y = 0; y < reader.getSizeY(); y++) for (int x = 0; x < reader.getSizeX(); x++) {
                    final int i = (y * reader.getSizeX() + x) * 2;
                    final int actual = (pixels[i] & 255) | (pixels[i + 1] & 255) << 8;
                    assertEquals(AnalysisFixtures.Source.value(c == 0 ? 3 : 1, z + 3, 2, x + bounds.minimumX(), y + bounds.minimumY()) & 65535, actual);
                }
            }
            final var annotations = metadata.getMapAnnotationValue(0);
            assertTrue(annotations.stream().anyMatch(p -> p.getName().equals("atlasalign.outputPlane.0.sourceSlice") && p.getValue().equals("3")));
            assertTrue(annotations.stream().anyMatch(p -> p.getName().equals("imagej.planeLabel.0.value") && p.getValue().equals("C3 Z3 T2")));
        }
        try (ImageReader reader = new ImageReader()) {
            final var maskMetadata = MetadataTools.createOMEXMLMetadata(); reader.setMetadataStore(maskMetadata);
            reader.setId(result.directory().resolve("roi-001-mask.ome.tif").toString());
            assertEquals(32, reader.getSizeZ()); assertEquals(1, reader.getSizeC());
            assertEquals(4, maskMetadata.getPlanePositionZ(0, 0).value(UNITS.MICROMETER).doubleValue());
            assertEquals(3, maskMetadata.getPlaneDeltaT(0, 0).value(UNITS.SECOND).doubleValue());
            final var masks = result.masks().get(0).masks();
            for (int z = 0; z < 32; z++) {
                final var pixels = reader.openBytes(z);
                for (int i = 0; i < pixels.length; i++) assertEquals(masks.get(z).get(i) ? 255 : 0, pixels[i] & 255);
            }
        }
        assertEquals(job, new AnalysisJobStore().load(result.directory().resolve("job.atlasalign-analysis.json")));
        final var manifest = new ObjectMapper().readTree(result.directory().resolve("manifest.json").toFile());
        assertEquals("NOT_RUN", manifest.path("prediction").asText());
        assertEquals(32, manifest.path("selection").path("lastSlice").asInt() - manifest.path("selection").path("firstSlice").asInt() + 1);
        assertTrue(result.seconds().containsKey("sourcePlaneLoading"));
        assertThrows(java.io.IOException.class, () -> new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { }));
    }
    @Test void imageJDefaultDepthDoesNotBecomeVerifiedPhysicalVolume() throws Exception {
        final var image = ij.IJ.createImage("XY calibrated only", "16-bit black", 80, 70, 2);
        image.getCalibration().pixelWidth = .5; image.getCalibration().pixelHeight = .5;
        image.getCalibration().setUnit("um");
        assertEquals(1, image.getCalibration().pixelDepth);
        final var source = new org.atlasalign.io.imagej.ImagePlusSourcePixelReader(image);
        final var original = AnalysisFixtures.job(new AnalysisFixtures.Source(), "xy-only", AnalysisSelection.Mode.STACK_3D);
        final var job = new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), image.getTitle(), source.snapshot(),
                original.sourceContext(), 0, 0, false,
                new AnalysisSelection(AnalysisSelection.Mode.STACK_3D, List.of(new AnalysisSelection.Channel(1, "signal")), 1, 2, 1),
                original.regions(), true, List.of(), "Known empty fixture", "");
        final var result = new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { });
        assertEquals(32, result.regions().get(0).sampleCount());
        assertEquals(0, result.regions().get(0).objectCount());
        assertNull(result.regions().get(0).volumeMm3()); assertNull(result.regions().get(0).objectsPerMm3());
        assertTrue(result.warnings().stream().anyMatch(w -> w.startsWith("Z spacing has not been verified")));
        final var reopened = new AnalysisJobStore().load(result.directory().resolve("job.atlasalign-analysis.json"));
        assertFalse(reopened.hasVerifiedZSpacing()); assertEquals(1, reopened.source().metadata().calibration().pixelDepth());
        assertEquals(job.source(), source.snapshot());
    }
    @Test void projectionIsTwoDimensionalAndPerPlaneMasksRefineOnlyTheCapturedVolume() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "projection", AnalysisSelection.Mode.PROJECTION_2D);
        final var result = new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { });
        assertEquals(16, result.regions().get(0).sampleCount()); assertNull(result.regions().get(0).volumeMm3());
        assertEquals(16 * .5 * .75 / 1e6, result.regions().get(0).areaMm2(), 1e-20);
        final var stack = AnalysisFixtures.job(source, "refined", AnalysisSelection.Mode.STACK_3D);
        final var roi = stack.regions().get(0);
        final var refined = new AnalysisRoi(roi.id(), roi.name(), roi.side(), roi.outline(),
                Map.of(3, List.of(AnalysisFixtures.rectangle("revised", RoiPartOperation.ADD, 30, 40, 31, 41))), List.of(), roi.guideDescription());
        final var mask = refined.rasterize(80, 70, stack.selection(), AnalysisService.bounds(stack), () -> false);
        assertEquals(4, mask.masks().get(0).cardinality()); assertEquals(16, mask.masks().get(1).cardinality());
        assertTrue(roi.perSliceOutlines().isEmpty());
    }
    @Test void cancelledOrChangedSourcePublishesNothingAndLeavesNoPendingFolder() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var job = AnalysisFixtures.job(source, "cancel", AnalysisSelection.Mode.STACK_3D);
        final AtomicBoolean stop = new AtomicBoolean();
        assertThrows(CancellationException.class, () -> new AnalysisService(source).run(job, temporary, stop::get, (s, p) -> { if (p >= .16) stop.set(true); }));
        try (var paths = Files.list(temporary)) { assertEquals(0, paths.count()); }
        assertThrows(IllegalStateException.class, () -> new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { if (p >= .75) source.changed = true; }));
        try (var paths = Files.list(temporary)) { assertEquals(0, paths.count()); }
    }
    @Test void setupChecksumAndCsvAreStrictAndPreserveUnmeasured() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var job = AnalysisFixtures.job(source, "save", AnalysisSelection.Mode.PLANE_2D);
        final Path saved = temporary.resolve("setup.json"); final var store = new AnalysisJobStore(); store.save(saved, job); assertEquals(job, store.load(saved));
        Files.writeString(saved, Files.readString(saved).replace("payloadSha256\" : \"", "payloadSha256\" : \"f"));
        assertThrows(java.io.IOException.class, () -> store.load(saved));
        final Path objects = temporary.resolve("objects.csv"); Files.writeString(objects, "object_id,source_x,source_y,source_z\n\"obj,1\",30,40,2\n");
        assertEquals("obj,1", ObjectCentreCsv.read(objects).get(0).id());
        Files.writeString(objects, "object_id,source_x,source_y,source_z\na,1,2,3\na,2,3,4\n"); assertThrows(java.io.IOException.class, () -> ObjectCentreCsv.read(objects));
        assertThrows(IllegalArgumentException.class, () -> new AnalysisSelection(AnalysisSelection.Mode.STACK_3D, job.selection().channels(), 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new AnalysisSelection(AnalysisSelection.Mode.PLANE_2D, job.selection().channels(), 1, 2, 1));
    }
    @Test void objectCentreCsvMustFitTheCapturedSourceAndSelectedZBeforeItCanBeImported() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "object-centres", AnalysisSelection.Mode.PLANE_2D);
        final Path objects = temporary.resolve("centres.csv");
        Files.writeString(objects, "object_id,source_x,source_y,source_z\nedge,79,69,2\n");
        assertEquals("edge", ObjectCentreCsv.read(objects, job).get(0).id());

        Files.writeString(objects, "object_id,source_x,source_y,source_z\noutside,80,40,2\n");
        final var outsideImage = assertThrows(java.io.IOException.class, () -> ObjectCentreCsv.read(objects, job));
        assertTrue(outsideImage.getMessage().contains("outside the current source image"));
        Files.writeString(objects, "object_id,source_x,source_y,source_z\nwrong-plane,40,40,1\n");
        final var outsidePlane = assertThrows(java.io.IOException.class, () -> ObjectCentreCsv.read(objects, job));
        assertTrue(outsidePlane.getMessage().contains("selected Z range 3–3"));
    }
    @Test void rawIntensityKeepsZerosAndSeparatesSaturatedAndNonfiniteSamples() throws Exception {
        final var original = AnalysisFixtures.job(new AnalysisFixtures.Source(), "raw", AnalysisSelection.Mode.PLANE_2D);
        for (final int depth : new int[]{8, 32}) {
            final var metadata = new org.atlasalign.core.SourceImageMetadata(80, 70, 1, 1, 1, depth,
                    List.of("signal"), List.of(new org.atlasalign.core.StackPlaneLabel(false, "")),
                    new org.atlasalign.core.CalibrationMetadata(1, 1, 1, 0, "pixel", ""));
            final var identity = new org.atlasalign.core.SourceImageSnapshot(metadata, "a".repeat(64));
            final org.atlasalign.application.export.SourcePixelReader source = new org.atlasalign.application.export.SourcePixelReader() {
                public org.atlasalign.core.SourceImageSnapshot snapshot() { return identity; }
                public PixelBlock readPlane(final int c, final int z, final int t, final Bounds b) {
                    final byte[] bytes = new byte[b.pixelCount()]; final float[] floats = new float[b.pixelCount()];
                    java.util.Arrays.fill(floats, 2);
                    final int first = (40 - b.minimumY()) * b.width() + 30 - b.minimumX();
                    bytes[first] = (byte) 255; floats[first] = Float.NaN; floats[first + b.width()] = Float.POSITIVE_INFINITY;
                    return depth == 8 ? new ByteBlock(b.width(), b.height(), bytes) : new FloatBlock(b.width(), b.height(), floats);
                }
            };
            final var job = new AnalysisJob(original.schema(), "raw-" + depth, "", original.sectionId(), "raw fixture", identity,
                    original.sourceContext(), 0, 0, false,
                    new AnalysisSelection(AnalysisSelection.Mode.PLANE_2D, List.of(new AnalysisSelection.Channel(1, "signal")), 1, 1, 1),
                    original.regions(), false, List.of(), "", "");
            final var result = new AnalysisService(source).run(job, temporary, () -> false, (s, p) -> { });
            final var intensity = result.intensities().get(0);
            assertNull(result.regions().get(0).objectCount()); assertNull(result.regions().get(0).areaMm2());
            if (depth == 8) {
                assertEquals(16, intensity.finiteSamples()); assertEquals(0, intensity.nonfiniteSamples());
                assertEquals(1, intensity.saturatedSamples()); assertEquals(255.0 / 16, intensity.rawMean());
                assertEquals(0, intensity.rawMinimum()); assertEquals(255, intensity.rawSum());
            } else {
                assertEquals(14, intensity.finiteSamples()); assertEquals(2, intensity.nonfiniteSamples());
                assertNull(intensity.saturatedSamples()); assertEquals(2, intensity.rawMean()); assertEquals(28, intensity.rawSum());
            }
        }
    }
}
