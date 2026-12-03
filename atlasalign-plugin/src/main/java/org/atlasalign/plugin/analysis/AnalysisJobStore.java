package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Versioned immutable jobs with a checksum over the exact saved JSON payload. */
public final class AnalysisJobStore {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    public void save(final Path destination, final AnalysisJob job) throws IOException {
        final var payloadNode = JSON.valueToTree(job);
        final byte[] payload = JSON.writeValueAsBytes(payloadNode);
        final var envelope = JSON.createObjectNode();
        envelope.put("schema", "atlasalign-analysis-envelope-v1");
        envelope.put("payloadSha256", hash(payload));
        envelope.set("payload", payloadNode);
        final Path path = destination.toAbsolutePath();
        if (Files.exists(path) && AnalysisJob.LEGACY_SCHEMA.equals(JSON.readTree(path.toFile()).path("payload").path("schema").asText()))
            Files.copy(path, path.resolveSibling(path.getFileName() + ".before-v2-" + java.util.UUID.randomUUID() + ".bak"));
        final Path temporary = Files.createTempFile(path.getParent(), ".analysis-", ".tmp");
        try {
            Files.write(temporary, JSON.writeValueAsBytes(envelope));
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    public AnalysisJob load(final Path path) throws IOException {
        if (Files.size(path) > 64L * 1024 * 1024) throw new IOException("Analysis job exceeds the supported record size");
        final com.fasterxml.jackson.databind.JsonNode root;
        try { root = JSON.readTree(Files.readAllBytes(path)); }
        catch (final com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IOException("Saved analysis setup is not valid JSON; the file may be incomplete or corrupt.", error);
        }
        final String expectedEnvelope = "atlasalign-analysis-envelope-v1";
        final String actualEnvelope = root == null ? "" : root.path("schema").asText("");
        if (!expectedEnvelope.equals(actualEnvelope)) throw new IOException(AnalysisFiles.schemaMismatch(actualEnvelope, expectedEnvelope));
        final var payloadNode = root.get("payload");
        if (payloadNode == null || payloadNode.isNull())
            throw new IOException("The saved analysis setup is incomplete or corrupt; its job payload is missing.");
        final String jobSchema = payloadNode.path("schema").asText("");
        if (!AnalysisJob.SCHEMA.equals(jobSchema) && !AnalysisJob.LEGACY_SCHEMA.equals(jobSchema))
            throw new IOException("The saved analysis setup contains an unsupported job type or version: "
                    + (jobSchema.isBlank() ? "unrecognized" : jobSchema) + ".");
        final byte[] payload;
        try { payload = JSON.writeValueAsBytes(payloadNode); }
        catch (final com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IOException("Could not validate the saved analysis setup payload.", error);
        }
        if (!hash(payload).equals(root.path("payloadSha256").asText()))
            throw new IOException("Saved analysis setup checksum does not match. The file may be incomplete or changed.");
        try { return JSON.readValue(payload, AnalysisJob.class); }
        catch (final com.fasterxml.jackson.core.JsonProcessingException | RuntimeException error) {
            throw new IOException("Saved analysis setup is corrupt or contains invalid captured input data.", error);
        }
    }
    static String hash(final byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (final NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
