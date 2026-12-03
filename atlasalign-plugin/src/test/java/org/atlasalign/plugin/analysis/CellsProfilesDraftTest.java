package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CellsProfilesDraftTest {
    @TempDir Path temporary;

    @Test
    void binaryZipRoundTripsRawCropsAndPathFreeMetadata() throws Exception {
        final byte[] crop = new byte[]{0, 1, 2, 3, 5, 8, 13, 21};
        final var example = example(crop);
        final byte[] secondCrop = new byte[]{34, 55, 89, 13};
        final var secondField = new CellsWorkflow.Example("sha256:" + "b".repeat(64), 8,
                41.5, 65.25, 2, CellsWorkflow.Decision.REJECT,
                new double[]{0.875, 0.25}, secondCrop, 37, 61, 1);
        final Path draft = temporary.resolve("training.atlasdraft.zip");

        CellsProfiles.saveDraft(draft, List.of(example, secondField));

        final byte[] archiveHeader = Files.readAllBytes(draft);
        assertArrayEquals(new byte[]{'P', 'K', 3, 4},
                java.util.Arrays.copyOf(archiveHeader, 4));
        try (ZipFile zip = new ZipFile(draft.toFile())) {
            assertNotNull(zip.getEntry("manifest.json"));
            assertNotNull(zip.getEntry("crops/crop-000001.bin"));
            assertNotNull(zip.getEntry("crops/crop-000002.bin"));
            try (InputStream input = zip.getInputStream(zip.getEntry("manifest.json"))) {
                final String manifest = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(manifest.contains("atlasalign-cell-training-draft-v2"));
                assertFalse(manifest.contains(Base64.getEncoder().encodeToString(crop)));
                assertFalse(manifest.contains("/" + "Users/"));
            }
            try (InputStream input = zip.getInputStream(zip.getEntry("crops/crop-000001.bin"))) {
                assertArrayEquals(crop, input.readAllBytes());
            }
        }

        final var restored = CellsProfiles.loadDraft(draft);
        assertEquals(2, restored.size());
        final var actual = restored.get(0);
        assertEquals(example.source(), actual.source());
        assertEquals(example.id(), actual.id());
        assertEquals(example.x(), actual.x());
        assertEquals(example.y(), actual.y());
        assertEquals(example.z(), actual.z());
        assertEquals(example.decision(), actual.decision());
        assertArrayEquals(example.features(), actual.features());
        assertArrayEquals(crop, actual.crop());
        assertEquals(example.originX(), actual.originX());
        assertEquals(example.originY(), actual.originY());
        assertEquals(example.originZ(), actual.originZ());
        final var second = restored.get(1);
        assertEquals(secondField.source(), second.source());
        assertEquals(secondField.id(), second.id());
        assertEquals(secondField.decision(), second.decision());
        assertArrayEquals(secondField.features(), second.features());
        assertArrayEquals(secondCrop, second.crop());
        assertEquals(secondField.originX(), second.originX());
        assertEquals(secondField.originY(), second.originY());
        assertEquals(secondField.originZ(), second.originZ());
    }

    @Test
    void legacyJsonDraftsRemainReadable() throws Exception {
        final var example = example(new byte[]{1, 4, 9, 16});
        final var second = new CellsWorkflow.Example("sha256:" + "b".repeat(64), 8,
                41.5, 65.25, 2, CellsWorkflow.Decision.REJECT,
                new double[]{0.875, 0.25}, new byte[]{34, 55, 89, 13}, 37, 61, 1);
        final Path legacy = temporary.resolve("older-training.json");
        AnalysisFiles.save(legacy, "atlasalign-cell-training-draft-v1", List.of(example, second));

        final var restored = CellsProfiles.loadDraft(legacy);

        assertEquals(2, restored.size());
        assertArrayEquals(example.crop(), restored.get(0).crop());
        assertArrayEquals(example.features(), restored.get(0).features());
        assertEquals(second.source(), restored.get(1).source());
        assertEquals(second.decision(), restored.get(1).decision());
        assertArrayEquals(second.crop(), restored.get(1).crop());
    }

    @Test
    void rejectsTamperedCropAndUnexpectedArchivePathWithoutExtracting() throws Exception {
        final Path original = temporary.resolve("original.zip");
        CellsProfiles.saveDraft(original, List.of(example(new byte[]{2, 3, 5, 7})));
        final Path corrupt = temporary.resolve("corrupt.zip");
        rewriteZip(original, corrupt, "crops/crop-000001.bin", new byte[]{9, 9, 9, 9});
        assertThrows(IOException.class, () -> CellsProfiles.loadDraft(corrupt));

        final Path unsafe = temporary.resolve("unsafe.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(unsafe))) {
            zip.putNextEntry(new ZipEntry("../outside.bin"));
            zip.write(new byte[]{1});
            zip.closeEntry();
        }
        assertThrows(IOException.class, () -> CellsProfiles.loadDraft(unsafe));
        assertFalse(Files.exists(temporary.resolve("outside.bin")));
    }

    private static CellsWorkflow.Example example(final byte[] crop) {
        return new CellsWorkflow.Example("sha256:" + "a".repeat(64), 7, 11.5, 23.25, 4,
                CellsWorkflow.Decision.CELL, new double[]{0.125, 0.75}, crop, 8, 19, 3);
    }

    private static void rewriteZip(final Path source, final Path destination,
            final String replacedName, final byte[] replacement) throws IOException {
        try (ZipFile input = new ZipFile(source.toFile());
                ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(destination))) {
            final var entries = input.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                output.putNextEntry(new ZipEntry(entry.getName()));
                if (entry.getName().equals(replacedName)) output.write(replacement);
                else try (InputStream bytes = input.getInputStream(entry)) { bytes.transferTo(output); }
                output.closeEntry();
            }
        }
    }
}
