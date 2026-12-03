package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisPersistenceContractTest {
    @TempDir Path temporary;

    @Test void wrongJsonKindNamesTheDetectedAndExpectedAnalysisFileTypes() throws Exception {
        final Path wrongKind = temporary.resolve("selected.json");
        AnalysisFiles.save(wrongKind, "atlasalign-detection-review-v1",
                new DetectionReview.Snapshot("a".repeat(64), List.of(), false, List.of()));

        final IOException error = assertThrows(IOException.class, () -> new AnalysisJobStore().load(wrongKind));
        assertTrue(error.getMessage().contains("saved prediction corrections"));
        assertTrue(error.getMessage().contains("saved analysis setup"));
    }

    @Test void corruptSetupIsRejectedAndLegacyJobMigrationKeepsExactSavedRoiData() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "legacy-exact", AnalysisSelection.Mode.STACK_3D);
        final Path legacyPath = temporary.resolve("legacy.atlasalign-analysis.json");
        final var legacyMapper = new com.fasterxml.jackson.databind.ObjectMapper()
                .enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
        final com.fasterxml.jackson.databind.node.ObjectNode legacyPayload = legacyMapper.valueToTree(job);
        legacyPayload.put("schema", AnalysisJob.LEGACY_SCHEMA);
        legacyPayload.remove("planeContext"); // v1 did not capture the cutting-plane context
        final var legacyRoot = legacyMapper.createObjectNode();
        legacyRoot.put("schema", "atlasalign-analysis-envelope-v1");
        legacyRoot.put("payloadSha256", AnalysisJobStore.hash(legacyMapper.writeValueAsBytes(legacyPayload)));
        legacyRoot.set("payload", legacyPayload);
        final byte[] exactLegacyBytes = legacyMapper.writeValueAsBytes(legacyRoot);
        Files.write(legacyPath, exactLegacyBytes);

        final AnalysisJob reopened = new AnalysisJobStore().load(legacyPath);
        assertEquals(AnalysisJob.SCHEMA, reopened.schema());
        assertEquals(job.source(), reopened.source());
        assertEquals(job.sourceContext(), reopened.sourceContext());
        assertEquals(job.selection(), reopened.selection());
        assertEquals(job.regions(), reopened.regions(), "all ROI parts and vertices must remain exact");
        assertEquals(job.objects(), reopened.objects());
        assertEquals(job.zSpacingEvidence(), reopened.zSpacingEvidence());
        assertNull(reopened.planeContext());

        new AnalysisJobStore().save(legacyPath, reopened);
        final Path backup;
        try (var files = Files.list(temporary)) {
            backup = files.filter(path -> path.getFileName().toString().contains(".before-v2-")
                    && path.getFileName().toString().endsWith(".bak")).findFirst().orElseThrow();
        }
        assertArrayEquals(exactLegacyBytes, Files.readAllBytes(backup), "the pre-migration record must be kept byte-for-byte");

        final Path corruptPath = temporary.resolve("corrupt.atlasalign-analysis.json");
        Files.writeString(corruptPath, "{\"schema\":");
        final IOException corrupt = assertThrows(IOException.class, () -> new AnalysisJobStore().load(corruptPath));
        assertTrue(corrupt.getMessage().contains("not valid JSON"));
    }
}
