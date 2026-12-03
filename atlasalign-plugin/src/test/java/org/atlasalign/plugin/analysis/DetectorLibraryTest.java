package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetectorLibraryTest {
    @TempDir Path temporary;

    @Test
    void savesReloadsListsExportsAndImportsPortable2dVersionWithJsonConfigAndLabels() throws Exception {
        final Path libraryRoot = Files.createDirectory(temporary.resolve("library"));
        final Path sourceFolder = Files.createDirectory(temporary.resolve("source assets"));
        final Map<String, Path> inputs = writeAssets(sourceFolder);
        final DetectorLibrary first = new DetectorLibrary(libraryRoot);
        final DetectorLibrary.Draft draft = twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs);

        final DetectorLibrary.StoredVersion saved = first.save(draft);
        assertEquals("Iba1", saved.marker());
        assertEquals(DetectorLibrary.Dimension.TWO_D, saved.dimension());
        assertEquals(3, saved.examples().get(0).annotations().size());
        assertEquals(List.of(DetectorLibrary.ReviewLabel.ACCEPTED,
                        DetectorLibrary.ReviewLabel.REJECTED, DetectorLibrary.ReviewLabel.UNSURE),
                saved.examples().get(0).annotations().stream()
                        .map(DetectorLibrary.ExampleAnnotation::label).toList());
        assertEquals(List.of(0.25, 0.75), saved.examples().get(0).annotations().get(0).featureVector());
        assertEquals(new DetectorLibrary.CorrectionKey("sha256:field-12",
                        new DetectorLibrary.NativeXYZ(11, 21, 7)),
                saved.examples().get(0).correctionKey(saved.examples().get(0).annotations().get(0)));
        assertEquals(saved, first.load(saved.reference()));
        assertEquals(List.of(saved), first.list());

        final Path exported = temporary.resolve("shared-model.atlasdetector.zip");
        first.exportPackage(saved.reference(), exported);
        final String manifest = manifestText(exported);
        assertTrue(manifest.contains("confocal-starter.json"));
        assertFalse(manifest.contains(sourceFolder.toAbsolutePath().toString()));

        final DetectorLibrary second = new DetectorLibrary(Files.createDirectory(temporary.resolve("other-library")));
        final DetectorLibrary.StoredVersion imported = second.importPackage(exported);
        assertEquals(saved, imported);
        assertEquals(imported, second.load(imported.reference()));
        final Path restoredConfig = temporary.resolve("confocal-starter-restored.json");
        second.copyAsset(imported.reference(), "confocal-starter", restoredConfig);
        assertArrayEquals(Files.readAllBytes(inputs.get("confocal-starter")), Files.readAllBytes(restoredConfig));
        assertThrows(IOException.class, () -> second.importPackage(exported));
        assertEquals(imported, second.load(imported.reference()));
    }

    @Test
    void versionLineageAndResultBindingStayOnExactImmutableIdVersion() throws Exception {
        final Path sourceFolder = Files.createDirectory(temporary.resolve("lineage-assets"));
        final Map<String, Path> inputs = writeAssets(sourceFolder);
        final DetectorLibrary library = new DetectorLibrary(Files.createDirectory(temporary.resolve("lineage-library")));
        final DetectorLibrary.StoredVersion original = library.save(
                twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs));
        final DetectorLibrary.StoredVersion next = library.save(
                twoDimensionalDraft("iba1-cell", "1.1.0", original.reference(), inputs));

        assertEquals(original.reference(), next.parentVersion());
        final DetectorLibrary.ResultBinding result = library.bindResult("run-2026-001", original.reference());
        assertEquals("run-2026-001", result.resultId());
        assertEquals(original, library.resolve(result));
        assertNotEquals(original.reference(), next.reference());
        assertThrows(FileAlreadyExistsException.class,
                () -> library.save(twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs)));
        assertEquals(original, library.resolve(result));
        assertEquals(2, library.list().size());
    }

    @Test
    void storesTrue3dZCalibrationAndNativeDepthForEachLabel() throws Exception {
        final Path source = temporary.resolve("three-d-model.bin");
        Files.write(source, new byte[]{1, 2, 3, 4});
        final var example = new DetectorLibrary.ExampleCrop("stack-example", "stack-crop",
                "sha256:pv-confocal-field", new DetectorLibrary.NativeXYZ(3, 5, 11),
                7, 8, 3, List.of(new DetectorLibrary.ExampleAnnotation("object-1",
                        new DetectorLibrary.NativeXYZ(4, 6, 12), DetectorLibrary.ReviewLabel.ACCEPTED,
                        "Iba1-positive cell", "", List.of(1.0, 0.0, 0.5))));
        final var draft = new DetectorLibrary.Draft("iba1-stack", "Iba1 stack detector", "Iba1", "1.0.0",
                DetectorLibrary.Dimension.THREE_D, null,
                List.of(new DetectorLibrary.ChannelSpec(1, "Iba1", DetectorLibrary.ChannelRole.MARKER_SIGNAL, "Iba1")),
                new DetectorLibrary.Calibration(0.22, 0.22, 0.65, "µm"), List.of(example),
                List.of(new DetectorLibrary.AssetSource("stack-model", DetectorLibrary.AssetKind.MODEL,
                                "stack-model.bin", "application/octet-stream", source),
                        new DetectorLibrary.AssetSource("stack-crop", DetectorLibrary.AssetKind.TRAINING_CROP,
                                "confocal-crop.tif", "image/tiff", source)),
                "2026-12-02T10:00:00Z");
        final DetectorLibrary library = new DetectorLibrary(Files.createDirectory(temporary.resolve("three-d-library")));

        final DetectorLibrary.StoredVersion stored = library.save(draft);
        final DetectorLibrary.StoredVersion loaded = library.load(stored.reference());
        assertEquals(DetectorLibrary.Dimension.THREE_D, loaded.dimension());
        assertEquals(0.65, loaded.calibration().pixelDepth());
        assertEquals(12, loaded.examples().get(0).annotations().get(0).nativePosition().z());
        assertEquals("sha256:pv-confocal-field", loaded.examples().get(0).sourceKey());
    }

    @Test
    void rejectsUnsafeUnexpectedEntriesAndCorruptAssetBytesWithoutPublishingOrExtracting() throws Exception {
        final Path sourceFolder = Files.createDirectory(temporary.resolve("archive-assets"));
        final Map<String, Path> inputs = writeAssets(sourceFolder);
        final DetectorLibrary sourceLibrary = new DetectorLibrary(Files.createDirectory(temporary.resolve("archive-source")));
        final DetectorLibrary.StoredVersion saved = sourceLibrary.save(
                twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs));
        final Path packageFile = temporary.resolve("original.atlasdetector.zip");
        sourceLibrary.exportPackage(saved.reference(), packageFile);

        final Map<String, byte[]> traversalEntries = readZip(packageFile);
        traversalEntries.put("../outside.bin", new byte[]{9});
        final Path unsafe = temporary.resolve("unsafe.zip");
        writeZip(unsafe, traversalEntries);
        final Path importRoot = Files.createDirectory(temporary.resolve("archive-import"));
        final DetectorLibrary target = new DetectorLibrary(importRoot);
        assertThrows(IOException.class, () -> target.importPackage(unsafe));
        assertFalse(Files.exists(temporary.resolve("outside.bin")));
        assertTrue(target.list().isEmpty());

        final Map<String, byte[]> tamperedEntries = readZip(packageFile);
        tamperedEntries.put("assets/pixel-model.bin", new byte[]{99, 98, 97});
        final Path corrupt = temporary.resolve("corrupt.zip");
        writeZip(corrupt, tamperedEntries);
        assertThrows(IOException.class, () -> target.importPackage(corrupt));
        assertTrue(target.list().isEmpty());
    }

    @Test
    void exportAndConcurrentSaveDoNotClobberExistingNames() throws Exception {
        final Path sourceFolder = Files.createDirectory(temporary.resolve("collision-assets"));
        final Map<String, Path> inputs = writeAssets(sourceFolder);
        final DetectorLibrary library = new DetectorLibrary(Files.createDirectory(temporary.resolve("collision-library")));
        final DetectorLibrary.Draft draft = twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs);
        final DetectorLibrary.StoredVersion saved = library.save(draft);
        final Path existingExport = temporary.resolve("keep-this.zip");
        Files.writeString(existingExport, "existing user data");
        assertThrows(FileAlreadyExistsException.class,
                () -> library.exportPackage(saved.reference(), existingExport));
        assertEquals("existing user data", Files.readString(existingExport));

        final Path concurrentRoot = Files.createDirectory(temporary.resolve("concurrent-library"));
        final DetectorLibrary concurrentLibrary = new DetectorLibrary(concurrentRoot);
        final CountDownLatch start = new CountDownLatch(1);
        final var executor = Executors.newFixedThreadPool(2);
        try {
            final var first = executor.submit(() -> saveAfter(start, concurrentLibrary, draft));
            final var second = executor.submit(() -> saveAfter(start, concurrentLibrary, draft));
            start.countDown();
            final List<Object> outcomes = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(DetectorLibrary.StoredVersion.class::isInstance).count());
            assertEquals(1, outcomes.stream().filter(IOException.class::isInstance).count());
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, concurrentLibrary.list().size());
    }

    @Test
    void draftRejectsExternalFilenamesMissingCropLabelsAndNonfiniteFeatures() throws Exception {
        final Path sourceFolder = Files.createDirectory(temporary.resolve("invalid-assets"));
        final Map<String, Path> inputs = writeAssets(sourceFolder);
        final var good = twoDimensionalDraft("iba1-cell", "1.0.0", null, inputs);
        assertThrows(IllegalArgumentException.class, () -> new DetectorLibrary.AssetSource("pixel-model",
                DetectorLibrary.AssetKind.MODEL, "../pixel.ilp", "application/octet-stream", inputs.get("pixel-model")));
        assertThrows(IllegalArgumentException.class, () -> new DetectorLibrary.ExampleAnnotation("bad",
                new DetectorLibrary.NativeXYZ(11, 21, 7), DetectorLibrary.ReviewLabel.ACCEPTED,
                "cell", "", List.of(Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> new DetectorLibrary.Draft("iba1-cell", "Iba1", "Iba1",
                "1.0.0", DetectorLibrary.Dimension.TWO_D, null, good.channels(), good.calibration(),
                good.examples(), List.of(good.assets().get(0), good.assets().get(1)),
                "2026-12-02T10:00:00Z"));
    }

    private static Object saveAfter(final CountDownLatch start,
            final DetectorLibrary library, final DetectorLibrary.Draft draft) {
        try {
            if (!start.await(5, TimeUnit.SECONDS)) return new IOException("start signal timed out");
            return library.save(draft);
        } catch (final Exception error) {
            return error instanceof IOException ? error : new IOException(error);
        }
    }

    private DetectorLibrary.Draft twoDimensionalDraft(final String detectorId,
            final String version, final DetectorLibrary.VersionReference parent,
            final Map<String, Path> paths) {
        final List<DetectorLibrary.ExampleAnnotation> annotations = List.of(
                new DetectorLibrary.ExampleAnnotation("cell-1", new DetectorLibrary.NativeXYZ(11, 21, 7),
                        DetectorLibrary.ReviewLabel.ACCEPTED, "Iba1-positive cell", "clear centre", List.of(0.25, 0.75)),
                new DetectorLibrary.ExampleAnnotation("debris-1", new DetectorLibrary.NativeXYZ(12, 22, 7),
                        DetectorLibrary.ReviewLabel.REJECTED, "debris", "not a cell", List.of(0.9, 0.1)),
                new DetectorLibrary.ExampleAnnotation("uncertain-1", new DetectorLibrary.NativeXYZ(13, 23, 7),
                        DetectorLibrary.ReviewLabel.UNSURE, "ambiguous object", "needs another view", List.of(0.5, 0.5)));
        final List<DetectorLibrary.AssetSource> assets = List.of(
                new DetectorLibrary.AssetSource("pixel-model", DetectorLibrary.AssetKind.MODEL,
                        "pixel-classifier.ilp", "application/octet-stream", paths.get("pixel-model")),
                new DetectorLibrary.AssetSource("confocal-starter", DetectorLibrary.AssetKind.CONFIGURATION,
                        "confocal-starter.json", "application/json", paths.get("confocal-starter")),
                new DetectorLibrary.AssetSource("training-crop", DetectorLibrary.AssetKind.TRAINING_CROP,
                        "field-crop.tif", "image/tiff", paths.get("training-crop")));
        final var example = new DetectorLibrary.ExampleCrop("field-crop-1", "training-crop",
                "sha256:field-12", new DetectorLibrary.NativeXYZ(10, 20, 7), 10, 10, 1, annotations);
        return new DetectorLibrary.Draft(detectorId, "Iba1 cell detector", "Iba1", version,
                DetectorLibrary.Dimension.TWO_D, parent,
                List.of(new DetectorLibrary.ChannelSpec(1, "Iba1", DetectorLibrary.ChannelRole.MARKER_SIGNAL, "Iba1"),
                        new DetectorLibrary.ChannelSpec(2, "Hoechst", DetectorLibrary.ChannelRole.NUCLEAR_STAIN, "")),
                new DetectorLibrary.Calibration(0.31, 0.31, 0.8, "µm"), List.of(example), assets,
                "2026-12-02T10:00:00Z");
    }

    private Map<String, Path> writeAssets(final Path folder) throws IOException {
        final Path model = folder.resolve("pixel-model.ilp");
        Files.write(model, new byte[]{1, 2, 3, 4, 5});
        final Path config = folder.resolve("confocal-starter.json");
        Files.writeString(config, "{\"axes\":\"zyxc\",\"marker\":\"Iba1\"}");
        final Path crop = folder.resolve("field-crop.tif");
        Files.write(crop, new byte[]{8, 7, 6, 5});
        return Map.of("pixel-model", model, "confocal-starter", config, "training-crop", crop);
    }

    private static String manifestText(final Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile()); InputStream input = zip.getInputStream(zip.getEntry("manifest.json"))) {
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static Map<String, byte[]> readZip(final Path archive) throws IOException {
        final Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            final Enumeration<? extends ZipEntry> enumeration = zip.entries();
            while (enumeration.hasMoreElements()) {
                final ZipEntry entry = enumeration.nextElement();
                try (InputStream input = zip.getInputStream(entry)) {
                    entries.put(entry.getName(), input.readAllBytes());
                }
            }
        }
        return entries;
    }

    private static void writeZip(final Path path, final Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (final var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }
}
