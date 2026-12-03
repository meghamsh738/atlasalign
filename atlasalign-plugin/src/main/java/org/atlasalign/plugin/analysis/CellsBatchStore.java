package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ij.ImagePlus;
import ij.gui.Roi;
import ij.io.FileInfo;
import java.awt.Rectangle;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.io.imagej.ImagePlusSourceImage;

/** Durable, source-specific resume records for saved-detector batch runs. */
final class CellsBatchStore {
    private static final String SCHEMA = "atlasalign-cells-batch-completion-v1";
    private static final String DIRECTORY = ".atlasalign-cells-batch";
    private static final long MAX_MANIFEST_BYTES = 64L * 1024 * 1024;
    private static final int HASH_BUFFER_BYTES = 64 * 1024;
    private static final List<String> SERIES_PROPERTY_KEYS = List.of(
            "series", "Series", "seriesIndex", "SeriesIndex",
            "seriesNumber", "SeriesNumber");
    private static final ConcurrentHashMap<String, LockReference> LOCKS =
            new ConcurrentHashMap<>();

    record RunKey(String fingerprint, SourceImageSnapshot source,
            String scopeKind, String scopeDescription,
            CellsEngine.Settings settings, CellsWorkflow.Profile profile,
            List<Integer> measurementChannels, JsonNode jobIdentity,
            RoiIdentity standaloneRoi) { }

    record RoiIdentity(int type, String name, int boundsX, int boundsY,
            int boundsWidth, int boundsHeight, int channel, int z, int frame,
            int stackPosition, String membershipSha256) { }

    private record SourceIdentity(String title, String originalPath,
            Map<String, String> seriesProperties) { }

    private record InputIdentity(SourceImageSnapshot source,
            SourceIdentity sourceIdentity, String scopeKind,
            String scopeDescription, CellsEngine.Settings settings,
            CellsWorkflow.Profile profile, List<Integer> measurementChannels,
            JsonNode jobIdentity, RoiIdentity standaloneRoi) { }

    private record Completion(String inputFingerprint,
            String resultFolderRelative, String resultManifestSha256,
            String completedAtUtc) { }

    private static final class LockReference {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger users = new AtomicInteger(1);
    }

    static final class Lease implements AutoCloseable {
        private final String key;
        private final LockReference reference;
        private boolean closed;

        private Lease(String key, LockReference reference) {
            this.key = key;
            this.reference = reference;
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            reference.lock.unlock();
            LOCKS.computeIfPresent(key, (ignored, current) -> {
                if (current != reference) return current;
                return reference.users.decrementAndGet() == 0 ? null : reference;
            });
        }
    }

    private CellsBatchStore() { }

    static RunKey key(ImagePlus image, AnalysisJob job, Roi roi,
            CellsEngine.Settings settings, CellsWorkflow.Profile profile,
            int[] measurementChannels, BooleanSupplier cancelled) {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(measurementChannels, "measurementChannels");
        Objects.requireNonNull(cancelled, "cancelled");
        checkCancelled(cancelled);

        final SourceImageSnapshot source = new ImagePlusSourceImage(image).snapshot();
        checkCancelled(cancelled);
        final String scopeKind;
        final String scopeDescription;
        final JsonNode jobIdentity;
        final RoiIdentity roiIdentity;
        if (job != null) {
            if (roi != null) {
                throw new IllegalArgumentException(
                        "Choose either captured AtlasAlign ROIs or one standalone ImageJ ROI");
            }
            scopeKind = "ATLASALIGN_ANALYSIS_JOB";
            scopeDescription = "Captured section ROIs; masks are evaluated independently";
            final ObjectNode jobNode = AnalysisFiles.JSON.valueToTree(job);
            jobNode.remove("jobId");
            jobIdentity = canonical(jobNode);
            roiIdentity = null;
        } else if (roi == null) {
            scopeKind = "STANDALONE_FULL_IMAGE";
            scopeDescription = settings.firstZ() == settings.lastZ()
                    ? "Entire source XY field on the selected source Z plane"
                    : "Entire source XY field across the selected source Z range";
            jobIdentity = null;
            roiIdentity = null;
        } else {
            scopeKind = "STANDALONE_IMAGEJ_ROI";
            scopeDescription = settings.firstZ() == settings.lastZ()
                    ? "Cloned ImageJ ROI on one selected source plane"
                    : "Cloned 2D ImageJ ROI extruded across the explicitly selected source Z range";
            jobIdentity = null;
            roiIdentity = roiIdentity(image, roi, cancelled);
        }

        final List<Integer> channels = Arrays.stream(measurementChannels)
                .peek(channel -> {
                    if (channel < 1 || channel > image.getNChannels()) {
                        throw new IllegalArgumentException(
                                "A selected measurement channel is outside this image");
                    }
                }).boxed().toList();
        if (channels.stream().distinct().count() != channels.size()) {
            throw new IllegalArgumentException("Measurement channels must be unique");
        }

        final InputIdentity identity = new InputIdentity(source,
                sourceIdentity(image), scopeKind, scopeDescription, settings,
                profile, channels, jobIdentity, roiIdentity);
        final JsonNode canonicalIdentity = canonical(
                AnalysisFiles.JSON.valueToTree(identity));
        final String fingerprint = AnalysisJobStore.hash(
                bytes(canonicalIdentity));
        return new RunKey(fingerprint, source, scopeKind, scopeDescription,
                settings, profile, channels, jobIdentity, roiIdentity);
    }

    /** A cancellation-aware, per-output-parent lock prevents duplicate runs in one Fiji process. */
    static Lease acquire(Path outputParent, RunKey key,
            BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(cancelled, "cancelled");
        final Path directory = stateDirectory(outputParent);
        final String lockKey = directory.toString() + "/" + key.fingerprint();
        final LockReference reference = LOCKS.compute(lockKey,
                (ignored, existing) -> {
                    if (existing == null) return new LockReference();
                    existing.users.incrementAndGet();
                    return existing;
                });
        boolean acquired = false;
        try {
            while (!acquired) {
                checkCancelled(cancelled);
                try {
                    acquired = reference.lock.tryLock(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("Waiting for the duplicate batch run was cancelled");
                }
            }
            return new Lease(lockKey, reference);
        } catch (RuntimeException error) {
            LOCKS.computeIfPresent(lockKey, (ignored, current) -> {
                if (current != reference) return current;
                return reference.users.decrementAndGet() == 0 ? null : reference;
            });
            throw error;
        }
    }

    /** Returns the previous result only when its checksum and all saved files still match. */
    static Optional<Path> findCompleted(Path outputParent, RunKey key,
            BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(cancelled, "cancelled");
        checkCancelled(cancelled);
        final Path directory = stateDirectory(outputParent);
        final Path recordFile = recordFile(directory, key);
        if (!Files.exists(recordFile, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        if (Files.isSymbolicLink(recordFile)
                || !Files.isRegularFile(recordFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("A saved batch completion record is not a regular file; it was left unchanged");
        }
        final Completion record;
        try {
            record = AnalysisFiles.load(recordFile, SCHEMA, Completion.class);
        } catch (IOException | RuntimeException error) {
            throw new IOException("The saved batch completion record could not be verified; it was left unchanged", error);
        }
        if (!key.fingerprint().equals(record.inputFingerprint())) {
            throw new IOException("The saved batch completion record belongs to a different input; it was left unchanged");
        }
        final Path result = resolveResultDirectory(directory.getParent(),
                record.resultFolderRelative());
        verifyResult(result, key, record.resultManifestSha256(), cancelled,
                true);
        return Optional.of(result);
    }

    /** Records a result only after its complete manifest and source artifacts validate. */
    static void recordCompleted(Path outputParent, RunKey key, Path result,
            BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(cancelled, "cancelled");
        // A published result must get its durable completion record even when
        // SwingWorker.cancel(true) interrupted the final caller.
        checkCancelled(cancelled, false);
        final Path directory = stateDirectory(outputParent);
        final Path root = directory.getParent();
        final Path resultReal = checkedResultDirectory(root, result);
        final Path manifest = resultReal.resolve("manifest.json");
        final String manifestSha256 = verifyResult(resultReal, key, null,
                cancelled, false);
        final String relative = root.relativize(resultReal).toString()
                .replace('\\', '/');
        final Completion completion = new Completion(key.fingerprint(),
                relative, manifestSha256, Instant.now().toString());
        AnalysisFiles.save(recordFile(directory, key), SCHEMA, completion);
        if (!manifestSha256.equals(AnalysisFiles.sha256(manifest))) {
            throw new IOException("The result manifest changed while its completion record was saved");
        }
    }

    private static String verifyResult(Path result, RunKey key,
            String expectedManifestSha256, BooleanSupplier cancelled,
            boolean checkThreadInterrupt)
            throws IOException {
        checkCancelled(cancelled, checkThreadInterrupt);
        if (Files.isSymbolicLink(result)
                || !Files.isDirectory(result, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The saved batch result folder is missing or unsafe; it was left unchanged");
        }
        final Path manifest = result.resolve("manifest.json");
        if (Files.isSymbolicLink(manifest)
                || !Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
                || Files.size(manifest) > MAX_MANIFEST_BYTES) {
            throw new IOException("The saved batch result manifest is missing or unreadable; it was left unchanged");
        }
        final String manifestSha256 = hashFile(manifest, cancelled,
                checkThreadInterrupt);
        if (expectedManifestSha256 != null
                && !expectedManifestSha256.equals(manifestSha256)) {
            throw new IOException("The saved batch result manifest changed; it was left unchanged");
        }
        final JsonNode envelope;
        try {
            envelope = AnalysisFiles.JSON.readTree(manifest.toFile());
        } catch (IOException | RuntimeException error) {
            throw new IOException("The saved batch result manifest is not valid AtlasAlign data; it was left unchanged", error);
        }
        if (!"atlasalign-cells-results-envelope-v1".equals(
                envelope.path("schema").asText())) {
            throw new IOException("The saved batch result has an unsupported manifest; it was left unchanged");
        }
        final JsonNode payload = envelope.path("payload");
        if (!"atlasalign-cells-results-v1".equals(
                payload.path("schema").asText())) {
            throw new IOException("The saved batch result manifest has an unsupported version; it was left unchanged");
        }
        final String payloadSha256 = AnalysisJobStore.hash(bytes(payload));
        if (!payloadSha256.equals(envelope.path("sha256").asText())) {
            throw new IOException("The saved batch result manifest checksum does not match; it was left unchanged");
        }
        if (!canonical(payload.path("source")).equals(
                canonical(AnalysisFiles.JSON.valueToTree(key.source())))) {
            throw new IOException("The saved batch result belongs to a different source image; it was left unchanged");
        }
        if (!key.scopeKind().equals(payload.path("scopeKind").asText())
                || !key.scopeDescription().equals(
                        payload.path("scopeDescription").asText())
                || !canonical(payload.path("settings")).equals(canonical(
                        AnalysisFiles.JSON.valueToTree(key.settings())))
                || !canonical(payload.path("profile")).equals(canonical(
                        AnalysisFiles.JSON.valueToTree(key.profile())))) {
            throw new IOException("The saved batch result does not match the selected analysis setup; it was left unchanged");
        }
        final JsonNode savedJob = payload.path("analysisJob");
        if (key.jobIdentity() == null) {
            if (!savedJob.isNull()) {
                throw new IOException("The saved batch result has a different scope type; it was left unchanged");
            }
        } else {
            if (!savedJob.isObject()) {
                throw new IOException("The saved batch result has a missing AtlasAlign input; it was left unchanged");
            }
            final ObjectNode normalizedJob = ((ObjectNode) savedJob).deepCopy();
            normalizedJob.remove("jobId");
            if (!canonical(normalizedJob).equals(key.jobIdentity())) {
                throw new IOException("The saved batch result belongs to a different AtlasAlign setup; it was left unchanged");
            }
        }
        verifyStandaloneRoi(payload.path("standaloneRoi"), key);
        verifyMeasurementChannels(payload.path("additionalMeasurementChannels"), key);
        verifyArtifacts(result, payload.path("artifactSha256"), cancelled,
                checkThreadInterrupt);
        return manifestSha256;
    }

    private static void verifyStandaloneRoi(JsonNode saved, RunKey key)
            throws IOException {
        final RoiIdentity expected = key.standaloneRoi();
        if (expected == null) {
            if (!saved.isNull()) {
                throw new IOException("The saved batch result contains an unexpected standalone ROI; it was left unchanged");
            }
            return;
        }
        if (!saved.isObject()
                || !expected.name().equals(saved.path("name").asText())
                || expected.boundsX() != saved.path("boundsX").asInt()
                || expected.boundsY() != saved.path("boundsY").asInt()
                || expected.boundsWidth() != saved.path("boundsWidth").asInt()
                || expected.boundsHeight() != saved.path("boundsHeight").asInt()
                || expected.channel() != saved.path("cPosition").asInt()
                || expected.z() != saved.path("zPosition").asInt()
                || expected.frame() != saved.path("tPosition").asInt()
                || (expected.z() == 0)
                        != saved.path("extrudedAcrossZ").asBoolean()) {
            throw new IOException("The saved batch result has a different standalone ROI; it was left unchanged");
        }
    }

    private static void verifyMeasurementChannels(JsonNode saved,
            RunKey key) throws IOException {
        if (!saved.isArray()) {
            throw new IOException("The saved batch result has no measurement-channel record; it was left unchanged");
        }
        final List<Integer> channels = new ArrayList<>();
        for (final JsonNode channel : saved) {
            if (!channel.canConvertToInt()) {
                throw new IOException("The saved batch result has an invalid measurement channel; it was left unchanged");
            }
            channels.add(channel.intValue());
        }
        if (!channels.equals(key.measurementChannels())) {
            throw new IOException("The saved batch result uses different measurement channels; it was left unchanged");
        }
    }

    private static void verifyArtifacts(Path result, JsonNode artifacts,
            BooleanSupplier cancelled, boolean checkThreadInterrupt)
            throws IOException {
        if (!artifacts.isObject()) {
            throw new IOException("The saved batch result has no artifact checksums; it was left unchanged");
        }
        final Map<String, String> expected = new TreeMap<>();
        final Iterator<Map.Entry<String, JsonNode>> fields = artifacts.fields();
        while (fields.hasNext()) {
            final Map.Entry<String, JsonNode> entry = fields.next();
            final String relative = entry.getKey();
            final String hash = entry.getValue().asText();
            final Path name;
            try { name = Path.of(relative); }
            catch (RuntimeException error) {
                throw new IOException("The saved batch result contains an invalid artifact path; it was left unchanged", error);
            }
            if (relative.isBlank() || name.isAbsolute() || name.getNameCount() != 1
                    || !name.normalize().equals(name)
                    || !hash.matches("[0-9a-f]{64}")) {
                throw new IOException("The saved batch result contains an unsafe artifact entry; it was left unchanged");
            }
            expected.put(relative, hash);
        }
        if (!expected.containsKey("cells.csv") || !expected.containsKey("regions.csv")
                || !expected.containsKey("marked-source.tif")) {
            throw new IOException("The saved batch result is missing a required output file; it was left unchanged");
        }
        for (final Map.Entry<String, String> artifact : expected.entrySet()) {
            checkCancelled(cancelled, checkThreadInterrupt);
            final Path file = result.resolve(artifact.getKey());
            if (Files.isSymbolicLink(file)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !artifact.getValue().equals(hashFile(file, cancelled,
                            checkThreadInterrupt))) {
                throw new IOException("A saved batch output is missing or changed: "
                        + artifact.getKey() + ". The result was left unchanged");
            }
        }
    }

    private static Path resolveResultDirectory(Path root, String relative)
            throws IOException {
        final Path name;
        try { name = Path.of(relative); }
        catch (RuntimeException error) {
            throw new IOException("The saved batch result folder path is invalid; it was left unchanged", error);
        }
        if (relative == null || relative.isBlank() || name.isAbsolute()
                || name.getNameCount() != 1 || !name.normalize().equals(name)) {
            throw new IOException("The saved batch result folder path is unsafe; it was left unchanged");
        }
        final Path result = root.resolve(name).normalize();
        if (!result.getParent().equals(root)) {
            throw new IOException("The saved batch result folder is outside the chosen output parent; it was left unchanged");
        }
        return result;
    }

    private static Path checkedResultDirectory(Path root, Path result)
            throws IOException {
        final Path normalized = result.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)
                || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Cell analysis did not produce a regular result folder");
        }
        final Path real = normalized.toRealPath();
        if (!real.getParent().equals(root)) {
            throw new IOException("Cell analysis produced a result outside the chosen output parent");
        }
        return real;
    }

    private static Path stateDirectory(Path outputParent) throws IOException {
        Objects.requireNonNull(outputParent, "outputParent");
        final Path normalized = outputParent.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalized)) {
            throw new IOException("Choose an existing output folder for batch results");
        }
        final Path root = normalized.toRealPath();
        if (!Files.isWritable(root)) {
            throw new IOException("The chosen batch output folder is not writable");
        }
        final Path directory = root.resolve(DIRECTORY);
        if (Files.isSymbolicLink(directory)) {
            throw new IOException("The batch completion folder is a symbolic link; it was left unchanged");
        }
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The batch completion path is not a regular folder");
        }
        return directory;
    }

    private static Path recordFile(Path directory, RunKey key) {
        return directory.resolve(key.fingerprint() + ".json");
    }

    private static SourceIdentity sourceIdentity(ImagePlus image) {
        final FileInfo info = image.getOriginalFileInfo();
        String path = "";
        if (info != null && info.fileName != null && !info.fileName.isBlank()) {
            try {
                path = (info.directory == null || info.directory.isBlank()
                        ? Path.of(info.fileName)
                        : Path.of(info.directory, info.fileName))
                        .toAbsolutePath().normalize().toString();
            } catch (RuntimeException ignored) {
                path = Objects.toString(info.directory, "")
                        + Objects.toString(info.fileName, "");
            }
        }
        final Map<String, String> series = new TreeMap<>();
        for (final String key : SERIES_PROPERTY_KEYS) {
            final Object value = image.getProperty(key);
            if (value instanceof CharSequence || value instanceof Number
                    || value instanceof Boolean) {
                final String text = value.toString().strip();
                if (!text.isEmpty() && text.length() <= 512) {
                    series.put(key, text);
                }
            }
        }
        return new SourceIdentity(Objects.toString(image.getTitle(), ""),
                path, Map.copyOf(series));
    }

    private static RoiIdentity roiIdentity(ImagePlus image, Roi roi,
            BooleanSupplier cancelled) {
        final Roi copy;
        try { copy = (Roi) roi.clone(); }
        catch (RuntimeException error) {
            throw new IllegalArgumentException("The selected ImageJ ROI could not be cloned", error);
        }
        final Rectangle bounds = copy.getBounds();
        final int left = Math.max(0, bounds.x);
        final int top = Math.max(0, bounds.y);
        final int right = (int) Math.max(left, Math.min((long) image.getWidth(),
                (long) bounds.x + bounds.width));
        final int bottom = (int) Math.max(top, Math.min((long) image.getHeight(),
                (long) bounds.y + bounds.height));
        final MessageDigest digest = digest();
        updateInt(digest, copy.getType());
        updateString(digest, Objects.toString(copy.getName(), ""));
        updateInt(digest, bounds.x); updateInt(digest, bounds.y);
        updateInt(digest, bounds.width); updateInt(digest, bounds.height);
        updateInt(digest, copy.getCPosition()); updateInt(digest, copy.getZPosition());
        updateInt(digest, copy.getTPosition()); updateInt(digest, copy.getPosition());
        for (int y = top; y < bottom; y++) {
            checkCancelled(cancelled);
            final byte[] row = new byte[right - left];
            for (int x = left; x < right; x++) {
                if (((x - left) & 4095) == 0) checkCancelled(cancelled);
                row[x - left] = (byte) (copy.contains(x, y) ? 1 : 0);
            }
            digest.update(row);
        }
        return new RoiIdentity(copy.getType(), Objects.toString(copy.getName(), ""),
                bounds.x, bounds.y, bounds.width, bounds.height,
                copy.getCPosition(), copy.getZPosition(), copy.getTPosition(),
                copy.getPosition(), java.util.HexFormat.of().formatHex(digest.digest()));
    }

    private static String hashFile(Path path, BooleanSupplier cancelled,
            boolean checkThreadInterrupt)
            throws IOException {
        final MessageDigest digest = digest();
        final byte[] buffer = new byte[HASH_BUFFER_BYTES];
        try (InputStream input = Files.newInputStream(path);
                DigestInputStream stream = new DigestInputStream(input, digest)) {
            while (stream.read(buffer) >= 0) {
                checkCancelled(cancelled, checkThreadInterrupt);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime has no SHA-256 provider", impossible);
        }
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24)); digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8)); digest.update((byte) value);
    }

    private static void updateString(MessageDigest digest, String value) {
        final byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        updateInt(digest, bytes.length); digest.update(bytes);
    }

    private static byte[] bytes(JsonNode node) {
        try { return AnalysisFiles.JSON.writeValueAsBytes(node); }
        catch (IOException error) {
            throw new IllegalArgumentException("Could not encode the cell batch input identity", error);
        }
    }

    private static JsonNode canonical(JsonNode node) {
        if (node == null || node.isNull() || node.isValueNode()) return node;
        if (node.isArray()) {
            final ArrayNode result = AnalysisFiles.JSON.createArrayNode();
            for (final JsonNode value : node) result.add(canonical(value));
            return result;
        }
        final ObjectNode result = AnalysisFiles.JSON.createObjectNode();
        final Map<String, JsonNode> fields = new TreeMap<>();
        final Iterator<Map.Entry<String, JsonNode>> iterator = node.fields();
        while (iterator.hasNext()) {
            final Map.Entry<String, JsonNode> entry = iterator.next();
            fields.put(entry.getKey(), entry.getValue());
        }
        fields.forEach((name, value) -> result.set(name, canonical(value)));
        return result;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        checkCancelled(cancelled, true);
    }

    private static void checkCancelled(BooleanSupplier cancelled,
            boolean checkThreadInterrupt) {
        if (cancelled.getAsBoolean()
                || checkThreadInterrupt && Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Cell batch resume check cancelled");
        }
    }
}
