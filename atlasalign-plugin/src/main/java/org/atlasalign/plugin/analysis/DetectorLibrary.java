package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Local, immutable library for portable detector versions and their examples.
 * The archive contains every referenced asset; source paths exist only on the
 * input {@link AssetSource} objects and are never serialized.
 */
public final class DetectorLibrary {
    public static final String ENVELOPE_SCHEMA = "atlasalign-detector-package-envelope-v1";
    public static final String VERSION_SCHEMA = "atlasalign-detector-version-v1";
    public static final String ARCHIVE_SUFFIX = ".atlasdetector.zip";

    private static final String MANIFEST_ENTRY = "manifest.json";
    private static final long MIB = 1024L * 1024;
    public static final long MAXIMUM_EXAMPLE_CROP_BYTES = 128L * MIB;
    private static final long MAX_MANIFEST_BYTES = 8 * MIB;
    private static final long MAX_MODEL_BYTES = 512 * MIB;
    private static final long MAX_CONFIGURATION_BYTES = 32 * MIB;
    private static final long MAX_CROP_BYTES = MAXIMUM_EXAMPLE_CROP_BYTES;
    private static final long MAX_OTHER_BYTES = 128 * MIB;
    private static final long MAX_TOTAL_ASSET_BYTES = 2L * 1024 * MIB;
    private static final long MAX_ARCHIVE_BYTES = MAX_TOTAL_ASSET_BYTES + 32 * MIB;
    private static final int MAX_ASSETS = 512;
    private static final int MAX_EXAMPLES = 512;
    private static final int MAX_ANNOTATIONS_PER_EXAMPLE = 100_000;
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern VERSION_PATTERN = Pattern.compile(
            "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9][A-Za-z0-9.-]{0,31})?");
    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern ASSET_ENTRY_PATTERN = Pattern.compile(
            "assets/[a-z0-9][a-z0-9_-]{0,63}\\.bin");
    private static final ObjectMapper JSON = strictJsonMapper();

    public enum Dimension { TWO_D, THREE_D }

    public enum AssetKind { MODEL, CONFIGURATION, TRAINING_CROP, OTHER }

    public enum ChannelRole { MARKER_SIGNAL, NUCLEAR_STAIN, REFERENCE, OTHER }

    public enum ReviewLabel { ACCEPTED, REJECTED, UNSURE }

    /** Zero-based native voxel coordinate; X/Y retain fractional pixel-centre positions. */
    public record NativeXYZ(double x, double y, int z) {
        public NativeXYZ {
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || z < 0) {
                throw new IllegalArgumentException("Native XYZ coordinates must be zero or greater");
            }
        }
    }

    /** Pixel sizes in the stated physical unit; Z may be unknown for a 2D detector. */
    public record Calibration(double pixelWidth, double pixelHeight,
            Double pixelDepth, String unit) {
        public Calibration {
            requirePositiveFinite(pixelWidth, "X calibration");
            requirePositiveFinite(pixelHeight, "Y calibration");
            if (pixelDepth != null) requirePositiveFinite(pixelDepth, "Z calibration");
            unit = requiredText(unit, "Calibration unit", 40);
        }
    }

    /** One-based source channel number plus its experimental meaning. */
    public record ChannelSpec(int channelNumber, String name, ChannelRole role,
            String marker) {
        public ChannelSpec {
            if (channelNumber < 1) {
                throw new IllegalArgumentException("Source channel numbers are one-based");
            }
            name = requiredText(name, "Channel name", 100);
            Objects.requireNonNull(role, "role");
            marker = marker == null ? "" : marker.strip();
            if (marker.length() > 100) throw new IllegalArgumentException("Channel marker is too long");
            if (role == ChannelRole.MARKER_SIGNAL && marker.isEmpty()) {
                throw new IllegalArgumentException("Name the marker measured by each marker-signal channel");
            }
        }
    }

    /** A human decision at one native XYZ location in an embedded crop. */
    public record ExampleAnnotation(String id, NativeXYZ nativePosition,
            ReviewLabel label, String className, String note, List<Double> featureVector) {
        public ExampleAnnotation {
            id = requiredId(id, "annotation id");
            Objects.requireNonNull(nativePosition, "nativePosition");
            Objects.requireNonNull(label, "label");
            className = requiredText(className, "Annotation class", 120);
            note = note == null ? "" : note.strip();
            if (note.length() > 1000) throw new IllegalArgumentException("Annotation note is too long");
            featureVector = List.copyOf(Objects.requireNonNull(featureVector, "featureVector"));
            if (featureVector.size() > 256 || featureVector.stream().anyMatch(value -> !Double.isFinite(value))) {
                throw new IllegalArgumentException("Example feature vectors must contain at most 256 finite values");
            }
        }
    }

    /** Crop bytes are embedded under assetId; its origin and labels stay in native coordinates. */
    public record ExampleCrop(String id, String assetId, String sourceKey, NativeXYZ nativeOrigin,
            int width, int height, int depth, List<ExampleAnnotation> annotations) {
        public ExampleCrop {
            id = requiredId(id, "example id");
            assetId = requiredId(assetId, "example crop asset id");
            sourceKey = requiredSourceKey(sourceKey);
            Objects.requireNonNull(nativeOrigin, "nativeOrigin");
            if (nativeOrigin.x() != Math.rint(nativeOrigin.x())
                    || nativeOrigin.y() != Math.rint(nativeOrigin.y())) {
                throw new IllegalArgumentException("Example crop origin X/Y must be integer native pixels");
            }
            if (width < 1 || height < 1 || depth < 1) {
                throw new IllegalArgumentException("Example crop dimensions must be positive");
            }
            annotations = List.copyOf(Objects.requireNonNull(annotations, "annotations"));
            if (annotations.size() > MAX_ANNOTATIONS_PER_EXAMPLE) {
                throw new IllegalArgumentException("Example contains too many annotations");
            }
            final Set<String> ids = new HashSet<>();
            for (final ExampleAnnotation annotation : annotations) {
                Objects.requireNonNull(annotation, "annotation");
                if (!ids.add(annotation.id())) throw new IllegalArgumentException("Example annotation IDs must be unique");
                final NativeXYZ point = annotation.nativePosition();
                if (!inside(point.x(), nativeOrigin.x(), width)
                        || !inside(point.y(), nativeOrigin.y(), height)
                        || !inside(point.z(), nativeOrigin.z(), depth)) {
                    throw new IllegalArgumentException("Example annotation lies outside its native crop");
                }
            }
        }

        /** Stable correction identity across retraining: path-free source key plus native XYZ. */
        public CorrectionKey correctionKey(final ExampleAnnotation annotation) {
            Objects.requireNonNull(annotation, "annotation");
            if (!annotations.contains(annotation)) throw new IllegalArgumentException("Annotation does not belong to this example crop");
            return new CorrectionKey(sourceKey, annotation.nativePosition());
        }
    }

    public record CorrectionKey(String sourceKey, NativeXYZ nativePosition) {
        public CorrectionKey {
            sourceKey = requiredSourceKey(sourceKey);
            Objects.requireNonNull(nativePosition, "nativePosition");
        }
    }

    /** File input for one embedded model, JSON config, image crop or supporting asset. */
    public record AssetSource(String id, AssetKind kind, String fileName,
            String mediaType, Path source) {
        public AssetSource {
            id = requiredId(id, "asset id");
            Objects.requireNonNull(kind, "kind");
            fileName = safeFileName(fileName);
            mediaType = requiredText(mediaType, "Asset media type", 120);
            if (!mediaType.matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")) {
                throw new IllegalArgumentException("Asset media type must look like type/subtype");
            }
            source = Objects.requireNonNull(source, "source").toAbsolutePath().normalize();
        }
    }

    /** A new immutable version to write. parentVersion is optional for the first version. */
    public record Draft(String detectorId, String name, String marker, String version,
            Dimension dimension, VersionReference parentVersion,
            List<ChannelSpec> channels, Calibration calibration,
            List<ExampleCrop> examples, List<AssetSource> assets, String createdAt) {
        public Draft {
            detectorId = requiredDetectorId(detectorId);
            name = requiredText(name, "Detector name", 200);
            marker = requiredText(marker, "Marker", 100);
            version = requiredVersion(version);
            Objects.requireNonNull(dimension, "dimension");
            channels = List.copyOf(Objects.requireNonNull(channels, "channels"));
            Objects.requireNonNull(calibration, "calibration");
            examples = List.copyOf(Objects.requireNonNull(examples, "examples"));
            assets = List.copyOf(Objects.requireNonNull(assets, "assets"));
            createdAt = validTimestamp(createdAt);
            validateMetadata(detectorId, marker, version, dimension, parentVersion,
                    channels, calibration, examples, assets);
        }
    }

    /** Stable handle to the exact content of one saved model version. */
    public record VersionReference(String detectorId, String version,
            String contentSha256) {
        public VersionReference {
            detectorId = requiredDetectorId(detectorId);
            version = requiredVersion(version);
            if (contentSha256 == null || !SHA256_PATTERN.matcher(contentSha256).matches()) {
                throw new IllegalArgumentException("Detector reference needs a lowercase SHA-256 digest");
            }
        }
    }

    /** Persistable metadata for one saved, portable detector version. */
    public record StoredVersion(VersionReference reference, String name, String marker,
            Dimension dimension, VersionReference parentVersion,
            List<ChannelSpec> channels, Calibration calibration,
            List<ExampleCrop> examples, List<AssetDescriptor> assets, String createdAt) {
        public StoredVersion {
            Objects.requireNonNull(reference, "reference");
            name = requiredText(name, "Detector name", 200);
            marker = requiredText(marker, "Marker", 100);
            Objects.requireNonNull(dimension, "dimension");
            channels = List.copyOf(Objects.requireNonNull(channels, "channels"));
            Objects.requireNonNull(calibration, "calibration");
            examples = List.copyOf(Objects.requireNonNull(examples, "examples"));
            assets = List.copyOf(Objects.requireNonNull(assets, "assets"));
            createdAt = validTimestamp(createdAt);
        }
    }

    /** Asset information contains no source path; bytes live inside the package. */
    public record AssetDescriptor(String id, AssetKind kind, String fileName,
            String mediaType, long byteCount, String sha256) {
        public AssetDescriptor {
            id = requiredId(id, "asset id");
            Objects.requireNonNull(kind, "kind");
            fileName = safeFileName(fileName);
            mediaType = requiredText(mediaType, "Asset media type", 120);
            if (!mediaType.matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+")) {
                throw new IllegalArgumentException("Asset media type must look like type/subtype");
            }
            if (byteCount < 1 || byteCount > maximumBytes(kind)) {
                throw new IllegalArgumentException("Asset size is outside the supported range for " + kind);
            }
            if (sha256 == null || !SHA256_PATTERN.matcher(sha256).matches()) {
                throw new IllegalArgumentException("Asset needs a lowercase SHA-256 digest");
            }
        }
    }

    /** Immutable link saved with a prediction/result so later versions cannot change its model. */
    public record ResultBinding(String resultId, VersionReference detector) {
        public ResultBinding {
            resultId = requiredText(resultId, "Result ID", 128);
            if (!resultId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
                throw new IllegalArgumentException("Result ID contains unsupported characters");
            }
            Objects.requireNonNull(detector, "detector");
        }
    }

    private record ManifestPayload(String schema, String detectorId, String name,
            String marker, String version, Dimension dimension,
            VersionReference parentVersion, List<ChannelSpec> channels,
            Calibration calibration, List<ExampleCrop> examples,
            List<AssetDescriptor> assets, String createdAt) { }

    private final Path root;

    /** Creates the selected local library folder if it does not exist. */
    public DetectorLibrary(final Path root) throws IOException {
        final Path requested = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        Files.createDirectories(requested);
        if (!Files.isDirectory(requested)) throw new IOException("Detector library location is not a folder: " + requested);
        this.root = requested.toRealPath();
    }

    public Path root() { return root; }

    /** Saves a new immutable version. Existing detector ID/version pairs are never replaced. */
    public StoredVersion save(final Draft draft) throws IOException {
        Objects.requireNonNull(draft, "draft");
        if (draft.parentVersion() != null) {
            if (!draft.detectorId().equals(draft.parentVersion().detectorId())
                    || draft.version().equals(draft.parentVersion().version())) {
                throw new IOException("A detector version must link to a different version of the same detector");
            }
            load(draft.parentVersion());
        }
        final Path destination = versionPath(draft.detectorId(), draft.version());
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(destination.toString());
        }
        final Path temporary = Files.createTempFile(root, ".detector-pending-", ".zip");
        try {
            final List<AssetDescriptor> descriptors = describeSources(draft.assets());
            final ManifestPayload payload = payload(draft, descriptors);
            final byte[] payloadBytes = JSON.writeValueAsBytes(JSON.valueToTree(payload));
            if (payloadBytes.length > MAX_MANIFEST_BYTES) {
                throw new IOException("Detector metadata exceeds the supported size");
            }
            final var envelope = JSON.createObjectNode();
            envelope.put("schema", ENVELOPE_SCHEMA);
            envelope.put("payloadSha256", AnalysisJobStore.hash(payloadBytes));
            envelope.set("payload", JSON.readTree(payloadBytes));
            final byte[] manifestBytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(envelope);
            if (manifestBytes.length > MAX_MANIFEST_BYTES) {
                throw new IOException("Detector manifest exceeds the supported size");
            }
            writeArchive(temporary, manifestBytes, draft.assets(), descriptors);
            final StoredVersion checked = readArchive(temporary, true);
            publishNoClobber(temporary, destination);
            return checked;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Lists readable version manifests in stable marker/name/version order. Asset bytes are checked by load(). */
    public List<StoredVersion> list() throws IOException {
        final List<StoredVersion> versions = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(root, "*" + ARCHIVE_SUFFIX)) {
            for (final Path file : files) {
                if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                final StoredVersion version = readArchive(file, false);
                if (!file.equals(versionPath(version.reference().detectorId(), version.reference().version()))) {
                    throw new IOException("Detector package filename does not match its saved ID and version: " + file.getFileName());
                }
                versions.add(version);
            }
        }
        versions.sort(Comparator.comparing(StoredVersion::marker, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(StoredVersion::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(v -> v.reference().detectorId())
                .thenComparing(v -> v.reference().version()));
        return List.copyOf(versions);
    }

    /** Lists versions for one marker and, when non-null, one 2D/3D input mode. */
    public List<StoredVersion> listForMarker(final String marker, final Dimension dimension) throws IOException {
        final String checkedMarker = requiredText(marker, "Marker", 100);
        return list().stream().filter(version -> version.marker().equalsIgnoreCase(checkedMarker))
                .filter(version -> dimension == null || version.dimension() == dimension).toList();
    }

    /** Loads and hashes all embedded assets before returning the version metadata. */
    public StoredVersion load(final VersionReference reference) throws IOException {
        Objects.requireNonNull(reference, "reference");
        final Path path = versionPath(reference.detectorId(), reference.version());
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Saved detector version is missing: " + reference.detectorId() + " " + reference.version());
        }
        final StoredVersion stored = readArchive(path, true);
        requireSameReference(reference, stored.reference());
        return stored;
    }

    /** Reads one bounded embedded asset without writing a temporary file or exposing a source path. */
    public byte[] readAssetBytes(final VersionReference reference, final String assetId,
            final long maximumBytes) throws IOException {
        Objects.requireNonNull(reference, "reference");
        final String checkedId = requiredId(assetId, "asset id");
        if (maximumBytes < 1) throw new IllegalArgumentException("Asset byte limit must be positive");
        final Path archive = versionPath(reference.detectorId(), reference.version());
        requireLocalArchive(archive);
        final StoredVersion version = readArchive(archive, false);
        requireSameReference(reference, version.reference());
        return readPackageAssetBytes(archive, version, checkedId, maximumBytes);
    }

    /** Fully verifies a portable archive without importing or publishing it. */
    public StoredVersion inspectPackage(final Path archive) throws IOException {
        final Path source = Objects.requireNonNull(archive, "archive").toAbsolutePath().normalize();
        if (!Files.isRegularFile(source) || Files.size(source) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Select a detector package ZIP within the supported size limit");
        }
        return readArchive(source, true);
    }

    /** Reads one bounded asset after checking archive structure and the selected asset checksum. */
    public byte[] readPackageAssetBytes(final Path archive, final String assetId,
            final long maximumBytes) throws IOException {
        final Path source = Objects.requireNonNull(archive, "archive").toAbsolutePath().normalize();
        if (!Files.isRegularFile(source) || Files.size(source) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Select a detector package ZIP within the supported size limit");
        }
        final StoredVersion version = readArchive(source, false);
        return readPackageAssetBytes(source, version, requiredId(assetId, "asset id"), maximumBytes);
    }

    /** Imports a portable package, preserving its embedded version and lineage without overwriting. */
    public StoredVersion importPackage(final Path archive) throws IOException {
        final Path source = Objects.requireNonNull(archive, "archive").toAbsolutePath().normalize();
        if (!Files.isRegularFile(source) || Files.size(source) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Select a detector package ZIP within the supported size limit");
        }
        final Path temporary = Files.createTempFile(root, ".detector-import-", ".zip");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            final StoredVersion checked = readArchive(temporary, true);
            final Path destination = versionPath(checked.reference().detectorId(), checked.reference().version());
            publishNoClobber(temporary, destination);
            return checked;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Exports a verified version to a new ZIP path; an existing file is left untouched. */
    public Path exportPackage(final VersionReference reference, final Path destination) throws IOException {
        load(reference);
        final Path source = versionPath(reference.detectorId(), reference.version());
        final Path target = absoluteDestination(destination);
        final Path temporary = Files.createTempFile(target.getParent(), ".detector-export-", ".zip");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            final StoredVersion checked = readArchive(temporary, true);
            requireSameReference(reference, checked.reference());
            publishNoClobber(temporary, target);
            return target;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Copies one embedded asset to a new local file after verifying its content hash. */
    public Path copyAsset(final VersionReference reference, final String assetId,
            final Path destination) throws IOException {
        Objects.requireNonNull(reference, "reference");
        final String checkedId = requiredId(assetId, "asset id");
        final Path archive = versionPath(reference.detectorId(), reference.version());
        requireLocalArchive(archive);
        final Path target = absoluteDestination(destination);
        final StoredVersion version = readArchive(archive, false);
        requireSameReference(reference, version.reference());
        final AssetDescriptor descriptor = version.assets().stream()
                .filter(asset -> asset.id().equals(checkedId)).findFirst()
                .orElseThrow(() -> new IOException("Detector version has no asset named " + checkedId));
        final Path temporary = Files.createTempFile(target.getParent(), ".detector-asset-", ".tmp");
        try {
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                final ZipEntry entry = zip.getEntry(assetEntry(descriptor.id()));
                if (entry == null) throw new IOException("Detector asset is missing from its package");
                copyAndCheck(zip.getInputStream(entry), temporary, descriptor.byteCount(),
                        descriptor.sha256(), maximumBytes(descriptor.kind()));
            }
            publishNoClobber(temporary, target);
            return target;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Creates a result record bound to the exact immutable detector bytes. */
    public ResultBinding bindResult(final String resultId,
            final VersionReference reference) throws IOException {
        load(reference);
        return new ResultBinding(resultId, reference);
    }

    /** Reopens the exact version named by a saved result binding. */
    public StoredVersion resolve(final ResultBinding binding) throws IOException {
        return load(Objects.requireNonNull(binding, "binding").detector());
    }

    private void writeArchive(final Path archive, final byte[] manifest,
            final List<AssetSource> sources, final List<AssetDescriptor> descriptors) throws IOException {
        final Map<String, AssetSource> sourceById = new HashMap<>();
        for (final AssetSource source : sources) sourceById.put(source.id(), source);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))) {
            putBytes(zip, MANIFEST_ENTRY, manifest);
            for (final AssetDescriptor descriptor : descriptors.stream()
                    .sorted(Comparator.comparing(AssetDescriptor::id)).toList()) {
                final AssetSource source = sourceById.get(descriptor.id());
                final ZipEntry entry = new ZipEntry(assetEntry(descriptor.id()));
                entry.setTime(0L);
                zip.putNextEntry(entry);
                final MessageDigest digest = digest();
                long count = 0;
                try (InputStream input = Files.newInputStream(source.source())) {
                    final byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        count += read;
                        if (count > descriptor.byteCount() || count > maximumBytes(descriptor.kind())) {
                            throw new IOException("Detector asset changed or exceeded its supported size while saving");
                        }
                        digest.update(buffer, 0, read);
                        zip.write(buffer, 0, read);
                    }
                }
                zip.closeEntry();
                if (count != descriptor.byteCount()
                        || !HexFormat.of().formatHex(digest.digest()).equals(descriptor.sha256())) {
                    throw new IOException("Detector asset changed while saving; no version was published");
                }
            }
        }
        if (Files.size(archive) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Detector package ZIP exceeds the supported size");
        }
    }

    private StoredVersion readArchive(final Path archive, final boolean verifyAssetBytes) throws IOException {
        if (!Files.isRegularFile(archive) || Files.size(archive) > MAX_ARCHIVE_BYTES) {
            throw new IOException("Detector package ZIP is missing or exceeds the supported size");
        }
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            final Map<String, ZipEntry> entries = safeEntries(zip);
            final ZipEntry manifestEntry = entries.get(MANIFEST_ENTRY);
            if (manifestEntry == null) throw new IOException("Detector package has no manifest.json");
            final byte[] manifestBytes = readBounded(zip.getInputStream(manifestEntry),
                    manifestEntry.getSize(), MAX_MANIFEST_BYTES);
            final JsonNode envelope;
            try {
                envelope = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(manifestBytes);
            } catch (final IOException error) {
                throw new IOException("Detector package manifest is not valid bounded JSON", error);
            }
            if (envelope == null || !ENVELOPE_SCHEMA.equals(envelope.path("schema").asText())) {
                throw new IOException("Detector package has an unsupported manifest schema");
            }
            final JsonNode payloadNode = envelope.get("payload");
            if (payloadNode == null || !payloadNode.isObject()) {
                throw new IOException("Detector package manifest is missing its version payload");
            }
            final byte[] payloadBytes = JSON.writeValueAsBytes(payloadNode);
            final String payloadSha256 = AnalysisJobStore.hash(payloadBytes);
            if (!payloadSha256.equals(envelope.path("payloadSha256").asText())) {
                throw new IOException("Detector package manifest checksum does not match");
            }
            final ManifestPayload payload;
            try {
                payload = JSON.treeToValue(payloadNode, ManifestPayload.class);
                validatePayload(payload);
            } catch (final RuntimeException | IOException error) {
                throw new IOException("Detector package metadata is incomplete or invalid", error);
            }
            final Set<String> expected = new HashSet<>();
            expected.add(MANIFEST_ENTRY);
            long totalBytes = 0;
            for (final AssetDescriptor descriptor : payload.assets()) {
                totalBytes = Math.addExact(totalBytes, descriptor.byteCount());
                if (totalBytes > MAX_TOTAL_ASSET_BYTES) {
                    throw new IOException("Detector package assets exceed the supported total size");
                }
                final String entryName = assetEntry(descriptor.id());
                expected.add(entryName);
                final ZipEntry entry = entries.get(entryName);
                if (entry == null || entry.getSize() != descriptor.byteCount()) {
                    throw new IOException("Detector package is missing an asset or its declared size does not match");
                }
                if (verifyAssetBytes) {
                    verifyEntry(zip, entry, descriptor);
                }
            }
            if (!expected.equals(entries.keySet())) {
                throw new IOException("Detector package contains an unexpected or missing archive entry");
            }
            return storedVersion(payload, payloadSha256);
        } catch (final ArithmeticException error) {
            throw new IOException("Detector package declares an invalid total asset size", error);
        }
    }

    private static Map<String, ZipEntry> safeEntries(final ZipFile zip) throws IOException {
        final Map<String, ZipEntry> entries = new HashMap<>();
        final Enumeration<? extends ZipEntry> enumeration = zip.entries();
        while (enumeration.hasMoreElements()) {
            final ZipEntry entry = enumeration.nextElement();
            final String name = entry.getName();
            if (entry.isDirectory() || !(MANIFEST_ENTRY.equals(name)
                    || ASSET_ENTRY_PATTERN.matcher(name).matches())) {
                throw new IOException("Detector package contains an unsafe archive entry");
            }
            if (entry.getSize() < 0 || entries.size() >= MAX_ASSETS + 1) {
                throw new IOException("Detector package has too many or unbounded archive entries");
            }
            if (entries.putIfAbsent(name, entry) != null) {
                throw new IOException("Detector package contains a duplicate archive entry");
            }
        }
        return entries;
    }

    private static void verifyEntry(final ZipFile zip, final ZipEntry entry,
            final AssetDescriptor descriptor) throws IOException {
        final MessageDigest digest = digest();
        long count = 0;
        try (InputStream input = zip.getInputStream(entry)) {
            final byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                count += read;
                if (count > descriptor.byteCount() || count > maximumBytes(descriptor.kind())) {
                    throw new IOException("Detector asset expands beyond its declared size");
                }
                digest.update(buffer, 0, read);
            }
        }
        if (count != descriptor.byteCount()
                || !HexFormat.of().formatHex(digest.digest()).equals(descriptor.sha256())) {
            throw new IOException("Detector asset checksum does not match: " + descriptor.id());
        }
    }

    private static byte[] readPackageAssetBytes(final Path archive,
            final StoredVersion version, final String assetId, final long maximumBytes)
            throws IOException {
        if (maximumBytes < 1) throw new IllegalArgumentException("Asset byte limit must be positive");
        final AssetDescriptor descriptor = version.assets().stream()
                .filter(asset -> asset.id().equals(assetId)).findFirst()
                .orElseThrow(() -> new IOException("Detector version has no asset named " + assetId));
        if (descriptor.byteCount() > maximumBytes || descriptor.byteCount() > Integer.MAX_VALUE) {
            throw new IOException("Detector asset is too large to read into memory: " + assetId);
        }
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            final ZipEntry entry = zip.getEntry(assetEntry(descriptor.id()));
            if (entry == null) throw new IOException("Detector asset is missing from its package");
            final byte[] bytes = readBounded(zip.getInputStream(entry), entry.getSize(), maximumBytes);
            if (!AnalysisJobStore.hash(bytes).equals(descriptor.sha256())) {
                throw new IOException("Detector asset checksum does not match: " + descriptor.id());
            }
            return bytes;
        }
    }

    private static void copyAndCheck(final InputStream input, final Path destination,
            final long expectedBytes, final String expectedSha256, final long maximumBytes)
            throws IOException {
        final MessageDigest digest = digest();
        long count = 0;
        try (InputStream source = input;
                var output = Files.newOutputStream(destination, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            final byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = source.read(buffer)) != -1) {
                count += read;
                if (count > expectedBytes || count > maximumBytes) {
                    throw new IOException("Detector asset expands beyond its declared size");
                }
                digest.update(buffer, 0, read);
                output.write(buffer, 0, read);
            }
        }
        if (count != expectedBytes || !HexFormat.of().formatHex(digest.digest()).equals(expectedSha256)) {
            throw new IOException("Detector asset checksum does not match");
        }
    }

    private static byte[] readBounded(final InputStream input, final long declaredBytes,
            final long limit) throws IOException {
        if (declaredBytes < 0 || declaredBytes > limit) {
            throw new IOException("Detector package manifest exceeds the supported size");
        }
        try (InputStream source = input; ByteArrayOutputStream output = new ByteArrayOutputStream((int) declaredBytes)) {
            final byte[] buffer = new byte[16 * 1024];
            long count = 0;
            int read;
            while ((read = source.read(buffer)) != -1) {
                count += read;
                if (count > limit || count > declaredBytes) {
                    throw new IOException("Detector package manifest expands beyond its declared size");
                }
                output.write(buffer, 0, read);
            }
            if (count != declaredBytes) throw new IOException("Detector package manifest is truncated");
            return output.toByteArray();
        }
    }

    private static List<AssetDescriptor> describeSources(final List<AssetSource> sources)
            throws IOException {
        if (sources.isEmpty() || sources.size() > MAX_ASSETS) {
            throw new IOException("Add between one and " + MAX_ASSETS + " detector assets");
        }
        final Set<String> ids = new HashSet<>();
        final List<AssetDescriptor> descriptors = new ArrayList<>();
        long total = 0;
        for (final AssetSource source : sources) {
            if (!ids.add(source.id())) throw new IOException("Detector asset IDs must be unique");
            if (!Files.isRegularFile(source.source())) {
                throw new IOException("Detector asset is missing or is not a file: " + source.fileName());
            }
            final long size = Files.size(source.source());
            if (size < 1 || size > maximumBytes(source.kind())) {
                throw new IOException("Detector asset exceeds the supported size: " + source.fileName());
            }
            total = Math.addExact(total, size);
            if (total > MAX_TOTAL_ASSET_BYTES) {
                throw new IOException("Detector package assets exceed the supported total size");
            }
            descriptors.add(new AssetDescriptor(source.id(), source.kind(), source.fileName(),
                    source.mediaType(), size, sha256(source.source())));
        }
        return List.copyOf(descriptors);
    }

    private static ManifestPayload payload(final Draft draft,
            final List<AssetDescriptor> descriptors) {
        return new ManifestPayload(VERSION_SCHEMA, draft.detectorId(), draft.name(), draft.marker(),
                draft.version(), draft.dimension(), draft.parentVersion(), draft.channels(),
                draft.calibration(), draft.examples(), descriptors, draft.createdAt());
    }

    private static StoredVersion storedVersion(final ManifestPayload payload,
            final String contentSha256) {
        return new StoredVersion(new VersionReference(payload.detectorId(), payload.version(), contentSha256),
                payload.name(), payload.marker(), payload.dimension(), payload.parentVersion(),
                payload.channels(), payload.calibration(), payload.examples(), payload.assets(), payload.createdAt());
    }

    private static void validatePayload(final ManifestPayload payload) {
        if (!VERSION_SCHEMA.equals(payload.schema())) throw new IllegalArgumentException("Unsupported detector version schema");
        validateMetadata(payload.detectorId(), payload.marker(), payload.version(), payload.dimension(),
                payload.parentVersion(), payload.channels(), payload.calibration(), payload.examples(), null);
        requiredText(payload.name(), "Detector name", 200);
        validTimestamp(payload.createdAt());
        if (payload.assets() == null || payload.assets().isEmpty() || payload.assets().size() > MAX_ASSETS) {
            throw new IllegalArgumentException("Detector package needs a bounded asset list");
        }
        final Set<String> ids = new HashSet<>();
        final Set<String> fileNames = new HashSet<>();
        final Set<String> exampleAssetIds = new HashSet<>();
        long total = 0;
        boolean hasModelOrConfig = false;
        for (final AssetDescriptor asset : payload.assets()) {
            Objects.requireNonNull(asset, "asset");
            if (!ids.add(asset.id())) throw new IllegalArgumentException("Detector asset IDs must be unique");
            if (!fileNames.add(asset.fileName())) throw new IllegalArgumentException("Detector asset filenames must be unique");
            total = Math.addExact(total, asset.byteCount());
            if (asset.kind() == AssetKind.MODEL || asset.kind() == AssetKind.CONFIGURATION) hasModelOrConfig = true;
        }
        if (!hasModelOrConfig || total > MAX_TOTAL_ASSET_BYTES) {
            throw new IllegalArgumentException("Detector package needs a model or configuration within the total size limit");
        }
        if (payload.examples().size() > MAX_EXAMPLES) throw new IllegalArgumentException("Detector package has too many training examples");
        final Set<String> exampleIds = new HashSet<>();
        for (final ExampleCrop example : payload.examples()) {
            if (!exampleIds.add(example.id())) throw new IllegalArgumentException("Training example IDs must be unique");
            final AssetDescriptor crop = payload.assets().stream()
                    .filter(asset -> asset.id().equals(example.assetId())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Training crop bytes are not embedded"));
            if (crop.kind() != AssetKind.TRAINING_CROP || !exampleAssetIds.add(crop.id())) {
                throw new IllegalArgumentException("Each training crop must be an embedded, uniquely referenced image asset");
            }
            validateCropDimension(payload.dimension(), example);
        }
        final long trainingAssets = payload.assets().stream()
                .filter(asset -> asset.kind() == AssetKind.TRAINING_CROP).count();
        if (trainingAssets != exampleAssetIds.size()) {
            throw new IllegalArgumentException("Every embedded training crop needs native XYZ and explicit labels");
        }
    }

    private static void validateMetadata(final String detectorId, final String marker,
            final String version, final Dimension dimension,
            final VersionReference parentVersion, final List<ChannelSpec> channels,
            final Calibration calibration, final List<ExampleCrop> examples,
            final List<AssetSource> sources) {
        requiredDetectorId(detectorId);
        requiredText(marker, "Marker", 100);
        requiredVersion(version);
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(calibration, "calibration");
        if (dimension == Dimension.THREE_D && calibration.pixelDepth() == null) {
            throw new IllegalArgumentException("A 3D detector needs native Z calibration");
        }
        if (parentVersion != null && (!detectorId.equals(parentVersion.detectorId())
                || version.equals(parentVersion.version()))) {
            throw new IllegalArgumentException("Version lineage must point to a different version of the same detector");
        }
        if (channels == null || channels.isEmpty() || channels.size() > 256) {
            throw new IllegalArgumentException("Record between one and 256 source channels");
        }
        final Set<Integer> channelNumbers = new HashSet<>();
        boolean matchingMarker = false;
        for (final ChannelSpec channel : channels) {
            Objects.requireNonNull(channel, "channel");
            if (!channelNumbers.add(channel.channelNumber())) {
                throw new IllegalArgumentException("Source channel numbers must be unique");
            }
            if (channel.role() == ChannelRole.MARKER_SIGNAL
                    && channel.marker().equalsIgnoreCase(marker.strip())) matchingMarker = true;
        }
        if (!matchingMarker) {
            throw new IllegalArgumentException("At least one channel must identify the detector marker as a marker-signal channel");
        }
        if (examples == null || examples.size() > MAX_EXAMPLES) {
            throw new IllegalArgumentException("Detector package has too many training examples");
        }
        for (final ExampleCrop example : examples) {
            Objects.requireNonNull(example, "example");
            validateCropDimension(dimension, example);
        }
        if (sources != null) {
            final Set<String> ids = new HashSet<>();
            boolean modelOrConfig = false;
            for (final AssetSource source : sources) {
                Objects.requireNonNull(source, "asset source");
                if (!ids.add(source.id())) throw new IllegalArgumentException("Detector asset IDs must be unique");
                if (source.kind() == AssetKind.MODEL || source.kind() == AssetKind.CONFIGURATION) modelOrConfig = true;
            }
            if (!modelOrConfig) throw new IllegalArgumentException("Add at least one detector model or configuration asset");
            final Set<String> cropAssetIds = new HashSet<>();
            for (final AssetSource source : sources) {
                if (source.kind() == AssetKind.TRAINING_CROP) cropAssetIds.add(source.id());
            }
            final Set<String> referencedCropIds = new HashSet<>();
            final Set<String> exampleIds = new HashSet<>();
            for (final ExampleCrop example : examples) {
                if (!exampleIds.add(example.id()) || !referencedCropIds.add(example.assetId())) {
                    throw new IllegalArgumentException("Training example IDs and crop assets must be unique");
                }
            }
            if (!cropAssetIds.equals(referencedCropIds)) {
                throw new IllegalArgumentException("Embed every cropped example image and attach its native XYZ annotations");
            }
        }
    }

    private static void validateCropDimension(final Dimension dimension, final ExampleCrop example) {
        if (dimension == Dimension.TWO_D && example.depth() != 1) {
            throw new IllegalArgumentException("A 2D detector example must contain exactly one native Z plane");
        }
        if (dimension == Dimension.THREE_D && example.depth() < 2) {
            throw new IllegalArgumentException("A 3D detector example must contain at least two native Z planes");
        }
    }

    private Path versionPath(final String detectorId, final String version) {
        return root.resolve(requiredDetectorId(detectorId) + "--" + requiredVersion(version) + ARCHIVE_SUFFIX);
    }

    private static void publishNoClobber(final Path staged, final Path destination) throws IOException {
        final Path target = absoluteDestination(destination);
        final Path parent = target.getParent();
        final String key = AnalysisJobStore.hash(target.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        final Path lock = parent.resolve(".atlasalign-publish-" + key.substring(0, 20) + ".lock");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
        try (FileChannel channel = FileChannel.open(lock,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            final byte[] token = UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            channel.write(ByteBuffer.wrap(token));
            channel.force(true);
        } catch (final FileAlreadyExistsException error) {
            throw new IOException("Another detector package is being published to this name; retry after it finishes", error);
        }
        try {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException error) {
                throw new IOException("The selected folder does not support atomic detector-package publication", error);
            }
        } finally {
            Files.deleteIfExists(lock);
        }
    }

    private static Path absoluteDestination(final Path destination) throws IOException {
        final Path target = Objects.requireNonNull(destination, "destination").toAbsolutePath().normalize();
        final Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException("Choose an existing folder for the detector package");
        }
        return target;
    }

    private static void requireSameReference(final VersionReference expected,
            final VersionReference actual) throws IOException {
        if (!expected.equals(actual)) {
            throw new IOException("The saved detector version differs from the ID/version/hash captured by this result");
        }
    }

    private static void requireLocalArchive(final Path archive) throws IOException {
        if (Files.isSymbolicLink(archive) || !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Saved detector version is missing or is not a regular library file");
        }
    }

    private static void putBytes(final ZipOutputStream zip, final String name,
            final byte[] bytes) throws IOException {
        final ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    private static long maximumBytes(final AssetKind kind) {
        return switch (kind) {
            case MODEL -> MAX_MODEL_BYTES;
            case CONFIGURATION -> MAX_CONFIGURATION_BYTES;
            case TRAINING_CROP -> MAX_CROP_BYTES;
            case OTHER -> MAX_OTHER_BYTES;
        };
    }

    private static String assetEntry(final String assetId) {
        return "assets/" + requiredId(assetId, "asset id") + ".bin";
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", error);
        }
    }

    private static String sha256(final Path path) throws IOException {
        final MessageDigest digest = digest();
        try (InputStream input = Files.newInputStream(path)) {
            final byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String requiredDetectorId(final String value) {
        final String checked = requiredText(value, "Detector ID", 64);
        if (!ID_PATTERN.matcher(checked).matches()) {
            throw new IllegalArgumentException("Detector ID must use lowercase letters, digits, underscores or hyphens");
        }
        return checked;
    }

    private static String requiredVersion(final String value) {
        final String checked = requiredText(value, "Detector version", 64);
        if (!VERSION_PATTERN.matcher(checked).matches()) {
            throw new IllegalArgumentException("Detector version must use a semantic version such as 1.0.0 or 1.1.0-trained");
        }
        return checked;
    }

    private static String requiredId(final String value, final String label) {
        final String checked = requiredText(value, label, 64);
        if (!ID_PATTERN.matcher(checked).matches()) {
            throw new IllegalArgumentException(label + " must use lowercase letters, digits, underscores or hyphens");
        }
        return checked;
    }

    private static String requiredSourceKey(final String value) {
        final String checked = requiredText(value, "Source key", 128);
        if (!checked.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")) {
            throw new IllegalArgumentException("Source key must be a path-free stable identifier");
        }
        return checked;
    }

    private static String safeFileName(final String value) {
        final String checked = requiredText(value, "Asset filename", 180);
        if (checked.equals(".") || checked.equals("..") || checked.contains("/")
                || checked.contains("\\") || checked.contains(":")
                || checked.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Asset filename must be a plain filename without a path");
        }
        return checked;
    }

    private static String requiredText(final String value, final String label,
            final int maximumLength) {
        final String checked = Objects.requireNonNull(value, label).strip();
        if (checked.isEmpty() || checked.length() > maximumLength
                || checked.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(label + " must be non-empty, readable text within " + maximumLength + " characters");
        }
        return checked;
    }

    private static String validTimestamp(final String value) {
        final String checked = requiredText(value, "Creation timestamp", 40);
        try {
            java.time.Instant.parse(checked);
        } catch (final java.time.format.DateTimeParseException error) {
            throw new IllegalArgumentException("Creation timestamp must be ISO-8601 UTC", error);
        }
        return checked;
    }

    private static void requirePositiveFinite(final double value, final String label) {
        if (!Double.isFinite(value) || value <= 0) {
            throw new IllegalArgumentException(label + " must be positive and finite");
        }
    }

    private static boolean inside(final double value, final double origin, final int length) {
        return value >= origin && value < origin + length;
    }

    private static ObjectMapper strictJsonMapper() {
        final ObjectMapper mapper = AnalysisFiles.JSON.copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(40).maxStringLength(2 * 1024 * 1024).build());
        return mapper;
    }
}
