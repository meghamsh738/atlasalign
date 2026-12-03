package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Small shared local artifact operations; no source-data mutation. */
public final class AnalysisFiles {
    public static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private AnalysisFiles() { }
    public static String sha256(Path path) throws IOException {
        try {
            final var digest = MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(path)) {
                byte[] bytes = new byte[1024 * 1024]; int n;
                while ((n = in.read(bytes)) >= 0) digest.update(bytes, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    public static void save(Path path, String schema, Object value) throws IOException {
        final var payload = JSON.valueToTree(value);
        final var root = JSON.createObjectNode().put("schema", schema)
                .put("sha256", AnalysisJobStore.hash(JSON.writeValueAsBytes(payload)));
        root.set("payload", payload);
        final Path target = path.toAbsolutePath(), temporary = Files.createTempFile(target.getParent(), ".record-", ".tmp");
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), root);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    public static <T> T load(Path path, String schema, Class<T> type) throws IOException {
        if (Files.size(path) > 64L * 1024 * 1024) throw new IOException("Record exceeds the supported size");
        final com.fasterxml.jackson.databind.JsonNode root;
        try { root = JSON.readTree(path.toFile()); }
        catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new IOException("Selected file is not valid AtlasAlign JSON; expected " + schemaLabel(schema) + ".", error);
        }
        final String actualSchema = root == null ? "" : root.path("schema").asText("");
        if (!schema.equals(actualSchema)) throw new IOException(schemaMismatch(actualSchema, schema));
        final var payload = root.get("payload");
        if (payload == null || payload.isNull() || payload.isMissingNode())
            throw new IOException("The saved " + schemaLabel(schema) + " is incomplete or corrupt; its payload is missing.");
        if (!AnalysisJobStore.hash(JSON.writeValueAsBytes(payload)).equals(root.path("sha256").asText()))
            throw new IOException("The saved " + schemaLabel(schema) + " checksum does not match. The file may be incomplete or changed.");
        try { return JSON.treeToValue(payload, type); }
        catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException error) {
            throw new IOException("The saved " + schemaLabel(schema) + " payload is corrupt or has the wrong content type.", error);
        }
    }

    static String schemaMismatch(final String actualSchema, final String expectedSchema) {
        return "This file contains " + schemaLabel(actualSchema) + "; choose " + schemaLabel(expectedSchema) + ".";
    }

    static String schemaLabel(final String schema) {
        if (schema == null || schema.isBlank()) return "unrecognized or incomplete AtlasAlign data";
        final String value = schema.startsWith("atlasalign-") ? schema.substring("atlasalign-".length()) : schema;
        final String normalized = value.replaceFirst("-envelope-v[0-9]+$", "")
                .replaceFirst("-v[0-9]+$", "");
        return switch (normalized) {
            case "analysis" -> "a saved analysis setup";
            case "detection" -> "a saved prediction result";
            case "preset" -> "an ilastik detection preset";
            case "detection-review" -> "saved prediction corrections";
            case "detection-queue" -> "a saved detection queue";
            case "detection-category-preset" -> "a saved category selection";
            default -> (schema.startsWith("atlasalign-") ? "AtlasAlign " : "")
                    + normalized.replace('-', ' ') + " data";
        };
    }
    public static void deleteOwnedTemporary(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
    public static String csv(Object value) { return value == null ? "" : "\"" + value.toString().replace("\"", "\"\"") + "\""; }
}
