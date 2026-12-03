package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CellsProfilesVersionImportTest {
    @TempDir Path temporary;

    @Test
    void rejectsUnsupportedMinorAndPatchVersionsBeforeInstallAndKeepsMajorVersionReusable() throws Exception {
        for (final String version : List.of("1.1.0", "1.0.1")) {
            final Path archive = writePackage("source-" + version.replace('.', '-'), version);
            final CellsProfiles target = new CellsProfiles(temporary.resolve("target-" + version));

            final IOException failure = assertThrows(IOException.class, () -> target.importDetector(archive));

            assertTrue(failure.getMessage().contains(version));
            assertTrue(target.profiles().isEmpty(), "unsupported package must not be installed");
        }

        final Path supportedArchive = writePackage("source-major", "1.0.0");
        final CellsProfiles target = new CellsProfiles(temporary.resolve("target-major"));
        final CellsWorkflow.Profile imported = target.importDetector(supportedArchive);

        assertEquals(1, imported.version());
        final List<CellsWorkflow.Example> reloaded = target.examples(imported);
        assertEquals(1, reloaded.size());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, reloaded.get(0).crop());
        assertEquals(imported, target.profiles().get(0));
    }

    private Path writePackage(final String name, final String version) throws IOException {
        final Path root = Files.createDirectory(temporary.resolve(name));
        final Path assets = Files.createDirectory(root.resolve("assets"));
        final Path modelFile = assets.resolve("model.json");
        final double[] accepted = new double[CellsEngine.featureNames().size()];
        final double[] rejected = new double[accepted.length];
        Arrays.fill(accepted, 0.75);
        Arrays.fill(rejected, -0.75);
        final CellsEngine.Model model = CellsEngine.fit(List.of(
                new CellsEngine.TrainingExample(accepted, true),
                new CellsEngine.TrainingExample(rejected, false)));
        Files.write(modelFile, AnalysisFiles.JSON.writeValueAsBytes(model));

        final Path configFile = assets.resolve("profile.json");
        Files.writeString(configFile, "{\"schema\":\"atlasalign-cells-profile-config-v1\","
                + "\"engineSchemaVersion\":1,\"markerChannel\":1,\"nuclearChannel\":0,"
                + "\"minDiameterMicrons\":1.0,\"maxDiameterMicrons\":4.0}");
        final Path cropFile = assets.resolve("crop.tif");
        Files.write(cropFile, new byte[]{1, 2, 3, 4});

        final var point = new DetectorLibrary.NativeXYZ(0, 0, 0);
        final var annotation = new DetectorLibrary.ExampleAnnotation("point-1", point,
                DetectorLibrary.ReviewLabel.ACCEPTED, "Iba1-positive cell", "", List.of(0.75));
        final var crop = new DetectorLibrary.ExampleCrop("example-1", "training-crop",
                "sha256:" + "a".repeat(64), point, 1, 1, 1, List.of(annotation));
        final var draft = new DetectorLibrary.Draft("test-detector", "Test detector", "Iba1", version,
                DetectorLibrary.Dimension.TWO_D, null,
                List.of(new DetectorLibrary.ChannelSpec(1, "Iba1",
                        DetectorLibrary.ChannelRole.MARKER_SIGNAL, "Iba1")),
                new DetectorLibrary.Calibration(0.65, 0.65, null, "µm"), List.of(crop),
                List.of(new DetectorLibrary.AssetSource("cells-model", DetectorLibrary.AssetKind.MODEL,
                                "cells-model.json", "application/json", modelFile),
                        new DetectorLibrary.AssetSource("cells-profile", DetectorLibrary.AssetKind.CONFIGURATION,
                                "cells-profile.json", "application/json", configFile),
                        new DetectorLibrary.AssetSource("training-crop", DetectorLibrary.AssetKind.TRAINING_CROP,
                                "crop.tif", "image/tiff", cropFile)),
                "2026-12-02T00:00:00Z");
        final DetectorLibrary source = new DetectorLibrary(root.resolve("library"));
        final DetectorLibrary.StoredVersion saved = source.save(draft);
        final Path archive = root.resolve("test.atlasdetector.zip");
        source.exportPackage(saved.reference(), archive);
        return archive;
    }
}
