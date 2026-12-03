package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.ShortProcessor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CellsBatchStoreTest {
    @TempDir Path temporary;

    @Test
    void completedResultResumesAfterReopenAndRejectsChangedArtifacts()
            throws Exception {
        final ImagePlus source = image();
        final ImagePlus reopened = image();
        try {
            final CellsEngine.Settings settings = settings();
            final CellsWorkflow.Profile profile = profile();
            final CellsBatchStore.RunKey key = CellsBatchStore.key(source,
                    null, null, settings, profile, new int[0], () -> false);
            final CellsBatchStore.RunKey reopenedKey = CellsBatchStore.key(
                    reopened, null, null, settings, profile, new int[0],
                    () -> false);
            assertEquals(key.fingerprint(), reopenedKey.fingerprint(),
                    "the same source reopened in a new ImagePlus resumes by content and metadata");

            final Path result = CellsResults.write(temporary, source, null,
                    null, settings, profile, List.of(), new int[0], () -> false);
            try (CellsBatchStore.Lease ignored = CellsBatchStore.acquire(
                    temporary, key, () -> false)) {
                assertTrue(CellsBatchStore.findCompleted(temporary, key,
                        () -> false).isEmpty());
                CellsBatchStore.recordCompleted(temporary, key, result,
                        () -> false);
                assertEquals(result.toRealPath(), CellsBatchStore.findCompleted(
                        temporary, reopenedKey, () -> false).orElseThrow(),
                        "a verified result is reused for the reopened source");
            }

            Files.writeString(result.resolve("cells.csv"), "changed",
                    StandardOpenOption.APPEND);
            assertThrows(IOException.class, () -> CellsBatchStore.findCompleted(
                    temporary, reopenedKey, () -> false),
                    "resume must reject an output whose saved artifact checksum changed");
        } finally {
            source.close();
            reopened.close();
        }
    }

    @Test
    void keySeparatesSeriesRoiDetectorAndMeasurementChannels()
            throws Exception {
        final ImagePlus image = image();
        final ImagePlus otherSeries = image();
        try {
            final var settings = settings();
            final var profile = profile();
            final var baseline = CellsBatchStore.key(image, null, null,
                    settings, profile, new int[0], () -> false);
            otherSeries.setProperty("seriesNumber", 2);
            final var anotherSeries = CellsBatchStore.key(otherSeries, null,
                    null, settings, profile, new int[0], () -> false);
            assertNotEquals(baseline.fingerprint(), anotherSeries.fingerprint(),
                    "same-pixel series remain separate completion entries");

            final var withRoi = CellsBatchStore.key(image, null,
                    new ij.gui.Roi(0, 0, 5, 5), settings, profile,
                    new int[0], () -> false);
            assertNotEquals(baseline.fingerprint(), withRoi.fingerprint());

            final var withMeasurementChannel = CellsBatchStore.key(image,
                    null, null, settings, profile, new int[]{1}, () -> false);
            assertNotEquals(baseline.fingerprint(),
                    withMeasurementChannel.fingerprint());

            final var anotherDetector = CellsBatchStore.key(image, null, null,
                    settings, new CellsWorkflow.Profile(profile.id(), 2,
                            "c".repeat(64), profile.name(), profile.marker(),
                            profile.threeD(), profile.markerChannel(),
                            profile.nuclearChannel(), profile.minDiameter(),
                            profile.maxDiameter(), false), new int[0],
                    () -> false);
            assertNotEquals(baseline.fingerprint(), anotherDetector.fingerprint());
            assertTrue(CellsBatchStore.findCompleted(temporary, anotherSeries,
                    () -> false).isEmpty(),
                    "an unrelated series never reuses another series' completion record");
        } finally {
            image.close();
            otherSeries.close();
        }
    }

    @Test
    void sameInputLockCanBeCancelledWithoutBlockingTheWorker()
            throws Exception {
        final ImagePlus image = image();
        try {
            final var key = CellsBatchStore.key(image, null, null, settings(),
                    profile(), new int[0], () -> false);
            try (CellsBatchStore.Lease ignored = CellsBatchStore.acquire(
                    temporary, key, () -> false)) {
                assertThrows(CancellationException.class,
                        () -> CellsBatchStore.acquire(temporary, key,
                                () -> true));
            }
        } finally {
            image.close();
        }
    }

    private static ImagePlus image() {
        final ImageStack stack = new ImageStack(8, 8);
        final short[] pixels = new short[64];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) pixels[y * 8 + x] = (short) (y * 10 + x);
        }
        stack.addSlice("C1 Z1", new ShortProcessor(8, 8, pixels, null));
        final ImagePlus image = new ImagePlus("batch-source.tif", stack);
        image.setDimensions(1, 1, 1);
        final Calibration calibration = new Calibration();
        calibration.pixelWidth = .5;
        calibration.pixelHeight = 1.0;
        calibration.pixelDepth = 2.0;
        calibration.setUnit("um");
        image.setCalibration(calibration);
        return image;
    }

    private static CellsEngine.Settings settings() {
        return new CellsEngine.Settings(1, 0, 1, 1, 1, 1.0, 5.0);
    }

    private static CellsWorkflow.Profile profile() {
        return new CellsWorkflow.Profile("batch-detector", 1,
                "b".repeat(64), "Batch detector", "Marker", false,
                1, 0, 1.0, 5.0, false);
    }
}
