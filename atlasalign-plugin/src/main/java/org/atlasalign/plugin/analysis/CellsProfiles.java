package org.atlasalign.plugin.analysis;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ij.ImagePlus;
import ij.ImageStack;
import ij.io.FileInfo;
import ij.io.FileSaver;
import ij.io.Opener;
import ij.measure.Calibration;
import ij.process.ImageProcessor;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Portable persistence adapter for the fixed single-marker cell-detector workflow. */
public final class CellsProfiles {
    private static final String CONFIG_SCHEMA = "atlasalign-cells-profile-config-v1";
    private static final String DRAFT_SCHEMA = "atlasalign-cell-training-draft-v2";
    private static final String LEGACY_DRAFT_SCHEMA = "atlasalign-cell-training-draft-v1";
    private static final String DRAFT_MANIFEST_ENTRY = "manifest.json";
    private static final String MODEL_ASSET = "cells-model";
    private static final String PROFILE_ASSET = "cells-profile";
    private static final long MAX_MODEL_JSON_BYTES = 16L * 1024 * 1024;
    private static final long MAX_CONFIG_JSON_BYTES = 2L * 1024 * 1024;
    private static final long MAX_TRAINING_CROP_BYTES = 256L * 1024 * 1024;
    private static final long MAX_DRAFT_MANIFEST_BYTES = 8L * 1024 * 1024;
    private static final long MAX_DRAFT_ARCHIVE_BYTES = MAX_TRAINING_CROP_BYTES
            + MAX_DRAFT_MANIFEST_BYTES + 1024L * 1024;
    private static final Pattern DRAFT_CROP_ENTRY = Pattern.compile("crops/crop-[0-9]{6}\\.bin");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final ObjectMapper DRAFT_JSON = strictDraftJsonMapper();
    private static final List<String> SERIES_PROPERTY_KEYS = List.of(
            "series", "Series", "seriesIndex", "SeriesIndex", "seriesNumber", "SeriesNumber");
    private static final Map<ImagePlus, SourceDigest> SOURCE_DIGESTS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private record ProfileConfig(String schema, int engineSchemaVersion,
            int markerChannel, int nuclearChannel, double minDiameterMicrons,
            double maxDiameterMicrons) { }

    private record DraftEnvelope(String schema, String sha256, DraftPayload payload) { }

    private record DraftPayload(List<DraftExampleMetadata> examples) { }

    private record DraftExampleMetadata(String source, int id, double x, double y, int z,
            CellsWorkflow.Decision decision, double[] features, int originX, int originY,
            int originZ, String cropEntry, String cropSha256) { }

    private record SourceDigest(ImageStack stack, int width, int height, int channels,
            int slices, int frames, int bitDepth, String fileSignature, String sha256) {
        boolean matches(final ImagePlus image) {
            return image.getStack() == stack && image.getWidth() == width
                    && image.getHeight() == height && image.getNChannels() == channels
                    && image.getNSlices() == slices && image.getNFrames() == frames
                    && image.getBitDepth() == bitDepth && !image.changes
                    && fileSignature.equals(sourceFileSignature(image));
        }
    }

    private record CropShape(int width, int height, int depth) { }

    private record ExampleKey(String source, long xBits, long yBits, int z) {
        static ExampleKey of(final CellsWorkflow.Example example) {
            return new ExampleKey(example.source(), Double.doubleToLongBits(example.x()),
                    Double.doubleToLongBits(example.y()), example.z());
        }
    }

    private final Path root;
    private volatile DetectorLibrary library;

    /** Keeps construction side-effect free; the library folder is created on first use. */
    public CellsProfiles(final Path root) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    /** Returns saved cell profiles; the built-in starter is owned by CellsStarter. */
    public List<CellsWorkflow.Profile> profiles() throws IOException {
        final List<CellsWorkflow.Profile> result = new ArrayList<>();
        for (final DetectorLibrary.StoredVersion stored : library().list()) {
            if (!isCellProfile(stored)) continue;
            result.add(toProfile(stored));
        }
        result.sort(Comparator.comparing(CellsWorkflow.Profile::marker, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CellsWorkflow.Profile::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CellsWorkflow.Profile::id)
                .thenComparingInt(CellsWorkflow.Profile::version));
        return List.copyOf(result);
    }

    /** Saves a fitted model and its reviewed examples as a new immutable profile version. */
    public CellsWorkflow.Profile save(final String name, final String marker,
            final ImagePlus image, final CellsEngine.Settings settings,
            final List<CellsWorkflow.Example> examples,
            final CellsWorkflow.Profile previous) throws IOException {
        final String checkedName = requiredText(name, "Profile name", 200);
        final String checkedMarker = requiredText(marker, "Marker", 100);
        final ImageContext context = imageContext(image, settings);
        final DetectorLibrary.VersionReference parent;
        final String detectorId;
        final int version;
        final List<CellsWorkflow.Example> allExamples;
        if (previous != null && !previous.starter()) {
            final DetectorLibrary.StoredVersion old = loadVersion(previous);
            final ProfileConfig oldConfig = profileConfig(old.reference());
            if (sameTrainingContext(previous, old, oldConfig, checkedMarker, context, settings)) {
                detectorId = previous.id();
                if (previous.version() == Integer.MAX_VALUE) throw new IOException("Detector version number is exhausted");
                version = previous.version() + 1;
                parent = old.reference();
                allExamples = dedupeExamples(examples(previous), examples);
            } else {
                detectorId = newDetectorId();
                version = 1;
                parent = null;
                allExamples = dedupeExamples(List.of(), examples);
            }
        } else {
            // Improving the built-in starter begins a separate, parent-less lineage.
            detectorId = newDetectorId();
            version = 1;
            parent = null;
            allExamples = dedupeExamples(List.of(), examples);
        }
        requireTrainingCropLimit(allExamples);
        if (allExamples.isEmpty()) throw new IOException("Add reviewed examples before saving a detector profile");
        final CellsEngine.Model model;
        try {
            model = CellsWorkflow.fitExamples(allExamples);
        } catch (final IllegalArgumentException error) {
            throw new IOException(error.getMessage(), error);
        }
        final byte[] modelBytes = AnalysisFiles.JSON.writeValueAsBytes(model);
        final ProfileConfig config = new ProfileConfig(CONFIG_SCHEMA, model.schemaVersion(),
                settings.markerChannel(), settings.nuclearChannel(), settings.minDiameterMicrons(),
                settings.maxDiameterMicrons());
        final byte[] configBytes = AnalysisFiles.JSON.writeValueAsBytes(config);
        if (modelBytes.length > MAX_MODEL_JSON_BYTES || configBytes.length > MAX_CONFIG_JSON_BYTES) {
            throw new IOException("Saved detector settings exceed the supported size");
        }

        final Path pending = Files.createTempDirectory(library().root(), ".cells-profile-assets-");
        try {
            final Path modelFile = pending.resolve("cells-model.json");
            final Path configFile = pending.resolve("cells-profile.json");
            Files.write(modelFile, modelBytes);
            Files.write(configFile, configBytes);
            final List<DetectorLibrary.AssetSource> assets = new ArrayList<>();
            assets.add(new DetectorLibrary.AssetSource(MODEL_ASSET, DetectorLibrary.AssetKind.MODEL,
                    "cells-model.json", "application/json", modelFile));
            assets.add(new DetectorLibrary.AssetSource(PROFILE_ASSET, DetectorLibrary.AssetKind.CONFIGURATION,
                    "cells-profile.json", "application/json", configFile));
            final List<DetectorLibrary.ExampleCrop> cropMetadata = new ArrayList<>();
            int exampleIndex = 0;
            for (final CellsWorkflow.Example example : allExamples) {
                exampleIndex++;
                final String assetId = cropAssetId(exampleIndex);
                final Path cropFile = pending.resolve(assetId + ".tif");
                final byte[] cropBytes = example.crop();
                if (cropBytes.length == 0 || cropBytes.length > DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES) {
                    throw new IOException("Training crop is empty or exceeds the supported size");
                }
                Files.write(cropFile, cropBytes);
                final CropShape shape = cropShape(cropFile);
                final DetectorLibrary.NativeXYZ origin = new DetectorLibrary.NativeXYZ(
                        example.originX(), example.originY(), example.originZ() - 1);
                final DetectorLibrary.NativeXYZ point = new DetectorLibrary.NativeXYZ(
                        example.x(), example.y(), example.z() - 1);
                final DetectorLibrary.ReviewLabel label = reviewLabel(example.decision());
                final DetectorLibrary.ExampleAnnotation annotation = new DetectorLibrary.ExampleAnnotation(
                        "point-" + example.id(), point, label, decisionName(example.decision()), "",
                        boxed(example.features()));
                cropMetadata.add(new DetectorLibrary.ExampleCrop("example-" + exampleIndex, assetId,
                        example.source(), origin, shape.width(), shape.height(), shape.depth(), List.of(annotation)));
                assets.add(new DetectorLibrary.AssetSource(assetId, DetectorLibrary.AssetKind.TRAINING_CROP,
                        "training-example-" + exampleIndex + ".tif", "image/tiff", cropFile));
            }
            final DetectorLibrary.Draft draft = new DetectorLibrary.Draft(detectorId, checkedName,
                    checkedMarker, semver(version), context.dimension(), parent,
                    context.channels(settings, checkedMarker), context.calibration(), cropMetadata, assets,
                    java.time.Instant.now().toString());
            final DetectorLibrary.StoredVersion saved = library().save(draft);
            return toProfile(saved);
        } finally {
            AnalysisFiles.deleteOwnedTemporary(pending);
        }
    }

    /** Imports a compatible portable cell-detector package into this local library. */
    public CellsWorkflow.Profile importDetector(final Path archive) throws IOException {
        final DetectorLibrary.StoredVersion inspected = library().inspectPackage(archive);
        requireCellProfile(inspected);
        validateCellAssets(inspected, library().readPackageAssetBytes(archive, PROFILE_ASSET, MAX_CONFIG_JSON_BYTES),
                library().readPackageAssetBytes(archive, MODEL_ASSET, MAX_MODEL_JSON_BYTES));
        return toProfile(library().importPackage(archive));
    }

    /** Exports one exact detector version for sharing; model/config/crops are all embedded. */
    public void exportDetector(final CellsWorkflow.Profile profile, final Path destination) throws IOException {
        final DetectorLibrary.StoredVersion stored = loadVersion(profile);
        library().exportPackage(stored.reference(), destination);
    }

    /** Reloads source-keyed, labelled training examples and their embedded TIFF crops. */
    public List<CellsWorkflow.Example> examples(final CellsWorkflow.Profile profile) throws IOException {
        final DetectorLibrary.StoredVersion stored = loadVersion(profile);
        final long totalBytes = stored.assets().stream()
                .filter(asset -> asset.kind() == DetectorLibrary.AssetKind.TRAINING_CROP)
                .mapToLong(DetectorLibrary.AssetDescriptor::byteCount).sum();
        if (totalBytes > MAX_TRAINING_CROP_BYTES) {
            throw new IOException("This profile's examples are too large to reopen together; export a smaller reviewed draft");
        }
        final List<CellsWorkflow.Example> examples = new ArrayList<>();
        for (final DetectorLibrary.ExampleCrop crop : stored.examples()) {
            final byte[] cropBytes = library().readAssetBytes(stored.reference(), crop.assetId(),
                    DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES);
            final int originX = exactPixel(crop.nativeOrigin().x());
            final int originY = exactPixel(crop.nativeOrigin().y());
            for (final DetectorLibrary.ExampleAnnotation annotation : crop.annotations()) {
                examples.add(new CellsWorkflow.Example(crop.sourceKey(), numericId(annotation.id()),
                        annotation.nativePosition().x(), annotation.nativePosition().y(),
                        annotation.nativePosition().z() + 1, decision(annotation), doubles(annotation.featureVector()),
                        cropBytes, originX, originY, crop.nativeOrigin().z() + 1));
            }
        }
        return List.copyOf(examples);
    }

    /** Loads the immutable JSON model bytes after verifying their checksum and profile fingerprint. */
    public CellsEngine.Model model(final CellsWorkflow.Profile profile) throws IOException {
        final DetectorLibrary.StoredVersion stored = loadVersion(profile);
        final byte[] bytes = library().readAssetBytes(stored.reference(), MODEL_ASSET, MAX_MODEL_JSON_BYTES);
        try {
            return AnalysisFiles.JSON.readValue(bytes, CellsEngine.Model.class);
        } catch (final IOException | RuntimeException error) {
            throw new IOException("Saved detector model is corrupt or uses an unsupported feature schema", error);
        }
    }

    /** Fails closed when a model's marker, input axes, channels, diameter recipe or calibration differs. */
    public void checkCompatibility(final CellsWorkflow.Profile profile, final ImagePlus image,
            final CellsEngine.Settings settings) throws IOException {
        final DetectorLibrary.StoredVersion stored = loadVersion(profile);
        final ProfileConfig config = profileConfig(stored.reference());
        final ImageContext context = imageContext(image, settings);
        validateProfileRecord(profile, stored, config);
        if (context.dimension() != stored.dimension()
                || profile.threeD() != (context.dimension() == DetectorLibrary.Dimension.THREE_D)) {
            throw new IOException("Detector dimensionality differs from this image selection; choose a matching 2D or 3D profile");
        }
        if (settings.markerChannel() != config.markerChannel()
                || settings.nuclearChannel() != config.nuclearChannel()
                || !same(settings.minDiameterMicrons(), config.minDiameterMicrons())
                || !same(settings.maxDiameterMicrons(), config.maxDiameterMicrons())) {
            throw new IOException("Detector marker/nuclear channels or physical diameter bounds differ from the saved profile");
        }
        if (!same(context.calibration().pixelWidth(), stored.calibration().pixelWidth())
                || !same(context.calibration().pixelHeight(), stored.calibration().pixelHeight())
                || !sameOptional(context.calibration().pixelDepth(), stored.calibration().pixelDepth())
                || !context.calibration().unit().equals(stored.calibration().unit())) {
            throw new IOException("Image acquisition scale differs from this saved detector; retrain or choose a compatible profile");
        }
        final long expectedChannels = stored.channels().size();
        if (expectedChannels != image.getNChannels()) {
            throw new IOException("Source channel count differs from the saved detector's declared channel roles");
        }
        requireChannelRoles(stored, settings, profile.marker());
    }

    /** Creates one immutable, path-free labelled example with a raw native-channel TIFF crop. */
    public CellsWorkflow.Example example(final ImagePlus image,
            final CellsEngine.Settings settings, final CellsEngine.Candidate candidate,
            final CellsWorkflow.Decision decision) throws IOException {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(decision, "decision");
        final ImageContext context = imageContext(image, settings);
        if (candidate.z() < settings.firstZ() || candidate.z() > settings.lastZ()) {
            throw new IOException("Candidate Z lies outside the selected source planes");
        }
        if (candidate.x() < 0 || candidate.y() < 0
                || candidate.x() >= image.getWidth() || candidate.y() >= image.getHeight()) {
            throw new IOException("Candidate centre lies outside the source image");
        }
        final String sourceKey = sourceKey(image, settings, context);
        final CropBounds bounds = cropBounds(image, settings, candidate, context.calibration());
        final byte[] crop = cropTiff(image, bounds, settings.frame());
        return new CellsWorkflow.Example(sourceKey, candidate.id(), candidate.x(), candidate.y(),
                candidate.z(), decision, candidate.features(), crop, bounds.x(), bounds.y(), bounds.firstZ());
    }

    /** Saves an editable local draft as a checksummed ZIP with raw crop assets. */
    public static void saveDraft(final Path file, final List<CellsWorkflow.Example> examples)
            throws IOException {
        final List<CellsWorkflow.Example> checked = validateExamples(examples);
        long totalCropBytes = 0;
        final List<DraftExampleMetadata> metadata = new ArrayList<>(checked.size());
        for (int index = 0; index < checked.size(); index++) {
            final CellsWorkflow.Example example = checked.get(index);
            final byte[] crop = example.crop();
            if (totalCropBytes > MAX_TRAINING_CROP_BYTES - crop.length) {
                throw new IOException("Training draft exceeds the supported 256 MiB of crop data");
            }
            totalCropBytes += crop.length;
            metadata.add(new DraftExampleMetadata(example.source(), example.id(), example.x(),
                    example.y(), example.z(), example.decision(), example.features(),
                    example.originX(), example.originY(), example.originZ(),
                    draftCropEntry(index + 1), AnalysisJobStore.hash(crop)));
        }
        final DraftPayload payload = new DraftPayload(List.copyOf(metadata));
        final JsonNode payloadNode = DRAFT_JSON.valueToTree(payload);
        final String digest = AnalysisJobStore.hash(DRAFT_JSON.writeValueAsBytes(payloadNode));
        final byte[] manifest = DRAFT_JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(new DraftEnvelope(DRAFT_SCHEMA, digest, payload));
        if (manifest.length > MAX_DRAFT_MANIFEST_BYTES) {
            throw new IOException("Training draft manifest exceeds the supported 8 MiB size");
        }

        final Path target = file.toAbsolutePath().normalize();
        final Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException("Choose an existing folder for the training draft");
        }
        if (Files.isSymbolicLink(target)) {
            throw new IOException("Training drafts cannot replace a symbolic link");
        }
        final Path temporary = Files.createTempFile(parent, ".cells-training-draft-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary);
                    ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
                zip.putNextEntry(new ZipEntry(DRAFT_MANIFEST_ENTRY));
                zip.write(manifest);
                zip.closeEntry();
                for (int index = 0; index < checked.size(); index++) {
                    putStoredZipEntry(zip, draftCropEntry(index + 1), checked.get(index).crop());
                }
            }
            if (Files.size(temporary) > MAX_DRAFT_ARCHIVE_BYTES) {
                throw new IOException("Training draft ZIP exceeds the supported size");
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (final AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Reloads a bounded binary draft or an earlier JSON draft without source paths. */
    public static List<CellsWorkflow.Example> loadDraft(final Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Choose a regular AtlasAlign training-draft file");
        }
        if (hasZipMagic(file)) return loadZipDraft(file);
        final CellsWorkflow.Example[] saved = AnalysisFiles.load(
                file, LEGACY_DRAFT_SCHEMA, CellsWorkflow.Example[].class);
        return validateExamples(Arrays.asList(saved));
    }

    private static List<CellsWorkflow.Example> loadZipDraft(final Path file) throws IOException {
        final long archiveBytes = Files.size(file);
        if (archiveBytes > MAX_DRAFT_ARCHIVE_BYTES) {
            throw new IOException("Training draft ZIP exceeds the supported size");
        }
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            final Map<String, ZipEntry> entries = new HashMap<>();
            final Enumeration<? extends ZipEntry> enumeration = zip.entries();
            int entryCount = 0;
            while (enumeration.hasMoreElements()) {
                final ZipEntry entry = enumeration.nextElement();
                if (++entryCount > 511 || entry.isDirectory()) {
                    throw new IOException("Training draft ZIP contains too many or invalid entries");
                }
                final String name = entry.getName();
                if (!DRAFT_MANIFEST_ENTRY.equals(name) && !DRAFT_CROP_ENTRY.matcher(name).matches()) {
                    throw new IOException("Training draft ZIP contains an unexpected entry");
                }
                if (entries.putIfAbsent(name, entry) != null) {
                    throw new IOException("Training draft ZIP contains duplicate entries");
                }
                final long limit = DRAFT_MANIFEST_ENTRY.equals(name)
                        ? MAX_DRAFT_MANIFEST_BYTES : DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES;
                if (entry.getSize() < 0 || entry.getSize() > limit) {
                    throw new IOException("Training draft ZIP contains an entry outside the supported size");
                }
            }

            final ZipEntry manifestEntry = entries.get(DRAFT_MANIFEST_ENTRY);
            if (manifestEntry == null) throw new IOException("Training draft ZIP is missing its manifest");
            final byte[] manifestBytes = readZipEntry(zip, manifestEntry, MAX_DRAFT_MANIFEST_BYTES);
            final JsonNode root;
            try {
                root = DRAFT_JSON.readTree(manifestBytes);
            } catch (final IOException | RuntimeException error) {
                throw new IOException("Training draft manifest is invalid or corrupt", error);
            }
            if (root == null || !root.isObject() || root.size() != 3
                    || !root.has("schema") || !root.has("sha256") || !root.has("payload")) {
                throw new IOException("Training draft manifest is incomplete or has unsupported fields");
            }
            if (!DRAFT_SCHEMA.equals(root.path("schema").asText())) {
                throw new IOException("This ZIP is not a supported AtlasAlign cell-training draft");
            }
            final String expectedDigest = root.path("sha256").asText("");
            if (!SHA256.matcher(expectedDigest).matches()) {
                throw new IOException("Training draft manifest has an invalid checksum");
            }
            final JsonNode payloadNode = root.get("payload");
            if (payloadNode == null || !payloadNode.isObject() || payloadNode.size() != 1
                    || !payloadNode.has("examples")) {
                throw new IOException("Training draft manifest payload is incomplete");
            }
            if (!expectedDigest.equals(AnalysisJobStore.hash(DRAFT_JSON.writeValueAsBytes(payloadNode)))) {
                throw new IOException("Training draft manifest checksum does not match");
            }

            final DraftPayload payload;
            try {
                payload = DRAFT_JSON.treeToValue(payloadNode, DraftPayload.class);
            } catch (final IOException | RuntimeException error) {
                throw new IOException("Training draft manifest has invalid example metadata", error);
            }
            if (payload.examples() == null || payload.examples().size() > 510) {
                throw new IOException("Training draft contains too many examples");
            }
            if (entries.size() != payload.examples().size() + 1) {
                throw new IOException("Training draft ZIP has missing or unused crop assets");
            }

            long totalCropBytes = 0;
            final List<CellsWorkflow.Example> result = new ArrayList<>(payload.examples().size());
            for (int index = 0; index < payload.examples().size(); index++) {
                final DraftExampleMetadata metadata = payload.examples().get(index);
                final String expectedEntry = draftCropEntry(index + 1);
                if (!expectedEntry.equals(metadata.cropEntry())
                        || metadata.cropSha256() == null
                        || !SHA256.matcher(metadata.cropSha256()).matches()) {
                    throw new IOException("Training draft refers to an invalid crop asset");
                }
                final ZipEntry cropEntry = entries.get(expectedEntry);
                if (cropEntry == null) throw new IOException("Training draft is missing a crop asset");
                if (totalCropBytes > MAX_TRAINING_CROP_BYTES - cropEntry.getSize()) {
                    throw new IOException("Training draft exceeds the supported 256 MiB of crop data");
                }
                totalCropBytes += cropEntry.getSize();
                final byte[] crop = readZipEntry(zip, cropEntry,
                        DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES);
                if (!metadata.cropSha256().equals(AnalysisJobStore.hash(crop))) {
                    throw new IOException("Training draft crop checksum does not match");
                }
                try {
                    result.add(new CellsWorkflow.Example(metadata.source(), metadata.id(),
                            metadata.x(), metadata.y(), metadata.z(), metadata.decision(),
                            metadata.features(), crop, metadata.originX(), metadata.originY(),
                            metadata.originZ()));
                } catch (final RuntimeException error) {
                    throw new IOException("Training draft contains invalid example data", error);
                }
            }
            return validateExamples(result);
        }
    }

    private static byte[] readZipEntry(final ZipFile zip, final ZipEntry entry,
            final long maximumBytes) throws IOException {
        final long declaredBytes = entry.getSize();
        if (declaredBytes < 0 || declaredBytes > maximumBytes) {
            throw new IOException("Training draft ZIP contains an entry outside the supported size");
        }
        final ByteArrayOutputStream output = new ByteArrayOutputStream(
                (int) Math.min(declaredBytes, 1024L * 1024));
        try (InputStream input = zip.getInputStream(entry)) {
            final byte[] buffer = new byte[64 * 1024];
            long readBytes = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (readBytes > maximumBytes - count) {
                    throw new IOException("Training draft ZIP entry expands beyond its supported size");
                }
                readBytes += count;
                output.write(buffer, 0, count);
            }
            if (readBytes != declaredBytes) {
                throw new IOException("Training draft ZIP entry size does not match its directory record");
            }
        }
        return output.toByteArray();
    }

    private static void putStoredZipEntry(final ZipOutputStream zip,
            final String name, final byte[] bytes) throws IOException {
        final CRC32 crc = new CRC32();
        crc.update(bytes);
        final ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        entry.setCompressedSize(bytes.length);
        entry.setCrc(crc.getValue());
        entry.setTime(0L);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    private static String draftCropEntry(final int index) {
        return String.format(Locale.ROOT, "crops/crop-%06d.bin", index);
    }

    private static boolean hasZipMagic(final Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            return input.read() == 'P' && input.read() == 'K';
        }
    }

    private static ObjectMapper strictDraftJsonMapper() {
        final ObjectMapper mapper = AnalysisFiles.JSON.copy()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(32).maxStringLength(2 * 1024 * 1024).build());
        return mapper;
    }

    private DetectorLibrary library() throws IOException {
        DetectorLibrary current = library;
        if (current != null) return current;
        synchronized (this) {
            current = library;
            if (current == null) library = current = new DetectorLibrary(root);
        }
        return current;
    }

    private DetectorLibrary.StoredVersion loadVersion(final CellsWorkflow.Profile profile) throws IOException {
        if (profile == null || profile.starter()) throw new IOException("The built-in starter is not stored in the custom profile library");
        final DetectorLibrary.VersionReference reference = reference(profile);
        final DetectorLibrary.StoredVersion stored = library().load(reference);
        requireCellProfile(stored);
        final ProfileConfig config = profileConfig(reference);
        validateProfileRecord(profile, stored, config);
        return stored;
    }

    private CellsWorkflow.Profile toProfile(final DetectorLibrary.StoredVersion stored) throws IOException {
        requireCellProfile(stored);
        final ProfileConfig config = profileConfig(stored.reference());
        requireChannelRoles(stored, config.markerChannel(), config.nuclearChannel(), stored.marker());
        final int version = requireMajorOnlyVersion(stored.reference());
        final int markerChannel = config.markerChannel();
        final int nuclearChannel = config.nuclearChannel();
        final boolean threeD = stored.dimension() == DetectorLibrary.Dimension.THREE_D;
        return new CellsWorkflow.Profile(stored.reference().detectorId(), version,
                stored.reference().contentSha256(), stored.name(), stored.marker(), threeD,
                markerChannel, nuclearChannel, config.minDiameterMicrons(), config.maxDiameterMicrons(), false);
    }

    private ProfileConfig profileConfig(final DetectorLibrary.VersionReference reference) throws IOException {
        final byte[] bytes = library().readAssetBytes(reference, PROFILE_ASSET, MAX_CONFIG_JSON_BYTES);
        try {
            final ProfileConfig config = AnalysisFiles.JSON.readValue(bytes, ProfileConfig.class);
            if (!CONFIG_SCHEMA.equals(config.schema()) || config.engineSchemaVersion() != 1
                    || config.markerChannel() < 1 || config.nuclearChannel() < 0
                    || !Double.isFinite(config.minDiameterMicrons())
                    || !Double.isFinite(config.maxDiameterMicrons())
                    || config.minDiameterMicrons() <= 0
                    || config.maxDiameterMicrons() < config.minDiameterMicrons()) {
                throw new IOException("Saved detector settings are incomplete or unsupported");
            }
            return config;
        } catch (final IOException | RuntimeException error) {
            throw new IOException("Saved detector configuration is corrupt", error);
        }
    }

    private static void validateCellAssets(final DetectorLibrary.StoredVersion stored,
            final byte[] configBytes, final byte[] modelBytes) throws IOException {
        requireCellProfile(stored);
        if (configBytes.length > MAX_CONFIG_JSON_BYTES || modelBytes.length > MAX_MODEL_JSON_BYTES) {
            throw new IOException("Cell detector configuration is too large");
        }
        final ProfileConfig config;
        final CellsEngine.Model model;
        try {
            config = AnalysisFiles.JSON.readValue(configBytes, ProfileConfig.class);
            model = AnalysisFiles.JSON.readValue(modelBytes, CellsEngine.Model.class);
        } catch (final IOException | RuntimeException error) {
            throw new IOException("Cell detector package does not contain a readable model and profile configuration", error);
        }
        if (!CONFIG_SCHEMA.equals(config.schema()) || config.engineSchemaVersion() != model.schemaVersion()
                || config.markerChannel() < 1 || config.nuclearChannel() < 0
                || !Double.isFinite(config.minDiameterMicrons())
                || !Double.isFinite(config.maxDiameterMicrons())
                || config.minDiameterMicrons() <= 0
                || config.maxDiameterMicrons() < config.minDiameterMicrons()) {
            throw new IOException("Cell detector package has unsupported saved settings");
        }
        requireChannelRoles(stored, config.markerChannel(), config.nuclearChannel(), stored.marker());
        if (!model.featureNames().contains("is_3d")) throw new IOException("Cell model feature schema is incomplete");
    }

    private static void validateProfileRecord(final CellsWorkflow.Profile profile,
            final DetectorLibrary.StoredVersion stored, final ProfileConfig config) throws IOException {
        if (!profile.id().equals(stored.reference().detectorId())
                || !profile.fingerprint().equals(stored.reference().contentSha256())
                || majorVersion(stored.reference().version()) != profile.version()
                || !profile.name().equals(stored.name()) || !profile.marker().equals(stored.marker())
                || profile.threeD() != (stored.dimension() == DetectorLibrary.Dimension.THREE_D)
                || profile.markerChannel() != config.markerChannel()
                || profile.nuclearChannel() != config.nuclearChannel()
                || !same(profile.minDiameter(), config.minDiameterMicrons())
                || !same(profile.maxDiameter(), config.maxDiameterMicrons())) {
            throw new IOException("Selected profile metadata differs from its immutable saved detector version");
        }
    }

    private static void requireCellProfile(final DetectorLibrary.StoredVersion stored) throws IOException {
        if (stored.assets().stream().noneMatch(asset -> asset.id().equals(MODEL_ASSET)
                && asset.kind() == DetectorLibrary.AssetKind.MODEL)
                || stored.assets().stream().noneMatch(asset -> asset.id().equals(PROFILE_ASSET)
                        && asset.kind() == DetectorLibrary.AssetKind.CONFIGURATION)) {
            throw new IOException("Package is not an AtlasAlign cell detector profile");
        }
        requireMajorOnlyVersion(stored.reference());
    }

    private static boolean isCellProfile(final DetectorLibrary.StoredVersion stored) {
        return stored.assets().stream().anyMatch(asset -> asset.id().equals(MODEL_ASSET)
                        && asset.kind() == DetectorLibrary.AssetKind.MODEL)
                && stored.assets().stream().anyMatch(asset -> asset.id().equals(PROFILE_ASSET)
                        && asset.kind() == DetectorLibrary.AssetKind.CONFIGURATION);
    }

    private boolean sameTrainingContext(final CellsWorkflow.Profile previous,
            final DetectorLibrary.StoredVersion stored, final ProfileConfig config,
            final String marker, final ImageContext context, final CellsEngine.Settings settings) {
        return previous.marker().equalsIgnoreCase(marker)
                && previous.threeD() == (context.dimension() == DetectorLibrary.Dimension.THREE_D)
                && previous.markerChannel() == settings.markerChannel()
                && previous.nuclearChannel() == settings.nuclearChannel()
                && same(previous.minDiameter(), settings.minDiameterMicrons())
                && same(previous.maxDiameter(), settings.maxDiameterMicrons())
                && config.markerChannel() == settings.markerChannel()
                && config.nuclearChannel() == settings.nuclearChannel()
                && same(config.minDiameterMicrons(), settings.minDiameterMicrons())
                && same(config.maxDiameterMicrons(), settings.maxDiameterMicrons())
                && stored.channels().equals(context.channels(settings, marker))
                && sameCalibration(stored.calibration(), context.calibration());
    }

    private static DetectorLibrary.VersionReference reference(final CellsWorkflow.Profile profile) {
        return new DetectorLibrary.VersionReference(profile.id(), semver(profile.version()), profile.fingerprint());
    }

    private static String semver(final int version) {
        if (version < 1) throw new IllegalArgumentException("Detector profile version must be positive");
        return version + ".0.0";
    }

    private static int majorVersion(final String version) throws IOException {
        try {
            final int result = Integer.parseInt(version.substring(0, version.indexOf('.')));
            if (result < 1) throw new NumberFormatException("version must be positive");
            return result;
        } catch (final RuntimeException error) {
            throw new IOException("Saved cell profile uses an unsupported version number", error);
        }
    }

    private static int requireMajorOnlyVersion(final DetectorLibrary.VersionReference reference)
            throws IOException {
        final int major = majorVersion(reference.version());
        if (!semver(major).equals(reference.version())) {
            throw new IOException("Detector version " + reference.version()
                    + " has a minor or patch number; AtlasAlign supports imported versions in "
                    + major + ".0.0 format.");
        }
        return major;
    }

    private static String newDetectorId() {
        return "cells-" + java.util.UUID.randomUUID().toString().replace("-", "");
    }

    private static String cropAssetId(final int index) {
        return String.format(Locale.ROOT, "crop-%04d", index);
    }

    private static List<CellsWorkflow.Example> dedupeExamples(
            final List<CellsWorkflow.Example> previous, final List<CellsWorkflow.Example> incoming)
            throws IOException {
        final Map<ExampleKey, CellsWorkflow.Example> merged = new LinkedHashMap<>();
        for (final CellsWorkflow.Example example : validateExamples(previous)) merged.put(ExampleKey.of(example), example);
        for (final CellsWorkflow.Example example : validateExamples(incoming)) {
            final ExampleKey key = ExampleKey.of(example);
            final CellsWorkflow.Example earlier = merged.get(key);
            if (earlier != null && example.decision() == CellsWorkflow.Decision.AUTO
                    && earlier.decision() != CellsWorkflow.Decision.AUTO) continue;
            merged.put(key, example);
        }
        return List.copyOf(merged.values());
    }

    private static List<CellsWorkflow.Example> validateExamples(
            final List<CellsWorkflow.Example> examples) throws IOException {
        if (examples == null || examples.size() > 510) throw new IOException("Training draft has too many examples");
        final List<CellsWorkflow.Example> result = new ArrayList<>(examples.size());
        for (final CellsWorkflow.Example example : examples) {
            if (example == null) throw new IOException("Training draft contains a missing example");
            final byte[] crop = example.crop();
            if (example.z() < 1 || example.originX() < 0 || example.originY() < 0
                    || example.originZ() < 1 || crop.length == 0
                    || crop.length > DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES) {
                throw new IOException("Training example has invalid native coordinates or crop data");
            }
            try {
                new DetectorLibrary.CorrectionKey(example.source(),
                        new DetectorLibrary.NativeXYZ(example.x(), example.y(), example.z() - 1));
            } catch (final IllegalArgumentException error) {
                throw new IOException("Training example has invalid native coordinates or source key", error);
            }
            if (Arrays.stream(example.features()).anyMatch(value -> !Double.isFinite(value))) {
                throw new IOException("Training example contains a nonfinite feature value");
            }
            result.add(example);
        }
        return List.copyOf(result);
    }

    private static void requireTrainingCropLimit(final List<CellsWorkflow.Example> examples)
            throws IOException {
        long totalBytes = 0;
        for (final CellsWorkflow.Example example : examples) {
            final int cropBytes = example.crop().length;
            if (totalBytes > MAX_TRAINING_CROP_BYTES - cropBytes) {
                throw new IOException("Training examples exceed the supported 256 MiB total crop size");
            }
            totalBytes += cropBytes;
        }
    }

    private static ImageContext imageContext(final ImagePlus image,
            final CellsEngine.Settings settings) throws IOException {
        Objects.requireNonNull(settings, "settings");
        requireUsableImage(image, settings);
        final boolean threeD = settings.lastZ() > settings.firstZ();
        final DetectorLibrary.Calibration calibration = captureCalibration(image.getCalibration(), threeD);
        final List<DetectorLibrary.ChannelSpec> channels = channelSpecs(image.getNChannels(), settings,
                "");
        return new ImageContext(threeD ? DetectorLibrary.Dimension.THREE_D : DetectorLibrary.Dimension.TWO_D,
                calibration, channels);
    }

    private record ImageContext(DetectorLibrary.Dimension dimension,
            DetectorLibrary.Calibration calibration, List<DetectorLibrary.ChannelSpec> channels) {
        ImageContext { channels = List.copyOf(channels); }
        List<DetectorLibrary.ChannelSpec> channels(final CellsEngine.Settings settings, final String marker) {
            return channelSpecs(channels.size(), settings, marker);
        }
    }

    private static List<DetectorLibrary.ChannelSpec> channelSpecs(final int channels,
            final CellsEngine.Settings settings, final String marker) {
        final List<DetectorLibrary.ChannelSpec> result = new ArrayList<>(channels);
        for (int channel = 1; channel <= channels; channel++) {
            final DetectorLibrary.ChannelRole role;
            final String label;
            if (channel == settings.markerChannel()) {
                role = DetectorLibrary.ChannelRole.MARKER_SIGNAL;
                label = marker.isBlank() ? "Marker signal" : marker;
            } else if (channel == settings.nuclearChannel()) {
                role = DetectorLibrary.ChannelRole.NUCLEAR_STAIN;
                label = "Nuclear stain";
            } else {
                role = DetectorLibrary.ChannelRole.OTHER;
                label = "Channel " + channel;
            }
            result.add(new DetectorLibrary.ChannelSpec(channel, label, role,
                    role == DetectorLibrary.ChannelRole.MARKER_SIGNAL ? marker.isBlank() ? "Marker" : marker : ""));
        }
        return List.copyOf(result);
    }

    private static void requireChannelRoles(final DetectorLibrary.StoredVersion stored,
            final CellsEngine.Settings settings, final String marker) throws IOException {
        requireChannelRoles(stored, settings.markerChannel(), settings.nuclearChannel(), marker);
    }

    private static void requireChannelRoles(final DetectorLibrary.StoredVersion stored,
            final int markerChannel, final int nuclearChannel, final String marker) throws IOException {
        final boolean markerMapped = stored.channels().stream().anyMatch(channel ->
                channel.channelNumber() == markerChannel
                        && channel.role() == DetectorLibrary.ChannelRole.MARKER_SIGNAL
                        && channel.marker().equalsIgnoreCase(marker));
        final boolean nuclearMapped = nuclearChannel == 0 || stored.channels().stream().anyMatch(channel ->
                channel.channelNumber() == nuclearChannel
                        && channel.role() == DetectorLibrary.ChannelRole.NUCLEAR_STAIN);
        if (!markerMapped || !nuclearMapped) {
            throw new IOException("Saved detector channel roles do not match its marker and nuclear-channel settings");
        }
    }

    private static void requireUsableImage(final ImagePlus image,
            final CellsEngine.Settings settings) throws IOException {
        Objects.requireNonNull(image, "image");
        if (image.getWidth() < 1 || image.getHeight() < 1 || image.getNChannels() < 1
                || image.getNSlices() < 1 || image.getNFrames() < 1
                || settings.markerChannel() > image.getNChannels()
                || (settings.nuclearChannel() > image.getNChannels())
                || (settings.nuclearChannel() != 0 && settings.nuclearChannel() == settings.markerChannel())
                || settings.lastZ() > image.getNSlices() || settings.frame() > image.getNFrames()
                || image.getStackSize() != image.getNChannels() * image.getNSlices() * image.getNFrames()) {
            throw new IOException("Selected cell-detection channels, Z planes or time point do not fit this image");
        }
        if (image.getBitDepth() == 24) {
            throw new IOException("Choose separate grayscale channels; RGB color images cannot train this detector");
        }
    }

    private static DetectorLibrary.Calibration captureCalibration(final Calibration calibration,
            final boolean threeD) throws IOException {
        if (calibration == null) throw new IOException("Calibrate the source image before saving or using a cell detector");
        final double factor = micronFactor(calibration.getUnit());
        final double x = calibration.pixelWidth * factor;
        final double y = calibration.pixelHeight * factor;
        final Double z = threeD ? calibration.pixelDepth * factor : null;
        if (!Double.isFinite(x) || !Double.isFinite(y) || x <= 0 || y <= 0
                || (z != null && (!Double.isFinite(z) || z <= 0))) {
            throw new IOException("Source image must have finite positive physical X/Y calibration"
                    + (threeD ? " and Z calibration" : ""));
        }
        try {
            return new DetectorLibrary.Calibration(x, y, z, "µm");
        } catch (final IllegalArgumentException error) {
            throw new IOException("Source image calibration is invalid", error);
        }
    }

    private static double micronFactor(final String unit) throws IOException {
        final String normalized = Objects.requireNonNullElse(unit, "").strip().toLowerCase(Locale.ROOT)
                .replace('μ', 'µ');
        return switch (normalized) {
            case "µm", "um", "micron", "microns", "micrometer", "micrometers",
                    "micrometre", "micrometres" -> 1.0;
            case "nm", "nanometer", "nanometers", "nanometre", "nanometres" -> 0.001;
            case "mm", "millimeter", "millimeters", "millimetre", "millimetres" -> 1000.0;
            case "cm", "centimeter", "centimeters", "centimetre", "centimetres" -> 10_000.0;
            case "m", "meter", "meters", "metre", "metres" -> 1_000_000.0;
            default -> throw new IOException("Set the image scale in a physical unit such as µm before using this detector");
        };
    }

    private static boolean sameCalibration(final DetectorLibrary.Calibration a,
            final DetectorLibrary.Calibration b) {
        return same(a.pixelWidth(), b.pixelWidth()) && same(a.pixelHeight(), b.pixelHeight())
                && sameOptional(a.pixelDepth(), b.pixelDepth()) && a.unit().equals(b.unit());
    }

    private static boolean sameOptional(final Double a, final Double b) {
        return a == null ? b == null : b != null && same(a, b);
    }

    private static boolean same(final double a, final double b) {
        return Double.compare(a, b) == 0 || Math.abs(a - b) <= 1e-6 * Math.max(Math.abs(a), Math.abs(b));
    }

    private static String sourceKey(final ImagePlus image, final CellsEngine.Settings settings,
            final ImageContext context) throws IOException {
        final String pixels = sourcePixelHash(image);
        final StringBuilder identity = new StringBuilder(512)
                .append("pixels=").append(pixels)
                .append(";mode=").append(context.dimension())
                .append(";C=").append(image.getNChannels())
                .append(";Z=").append(image.getNSlices())
                .append(";T=").append(image.getNFrames())
                .append(";frame=").append(settings.frame())
                .append(";zRange=").append(settings.firstZ()).append('-').append(settings.lastZ())
                .append(";markerC=").append(settings.markerChannel())
                .append(";nuclearC=").append(settings.nuclearChannel())
                .append(";minD=").append(Double.toHexString(settings.minDiameterMicrons()))
                .append(";maxD=").append(Double.toHexString(settings.maxDiameterMicrons()))
                .append(";cal=").append(context.calibration());
        for (final String key : SERIES_PROPERTY_KEYS) {
            final Object value = image.getProperty(key);
            if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
                final String text = value.toString().strip();
                if (!text.isEmpty() && !text.contains("/") && !text.contains("\\")) {
                    identity.append(';').append(key).append('=').append(text);
                }
            }
        }
        for (int channel = 1; channel <= image.getNChannels(); channel++) {
            identity.append(";channel-").append(channel).append("-label=")
                    .append(pathFreeChannelLabel(image, channel));
        }
        return "sha256:" + AnalysisJobStore.hash(identity.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String sourcePixelHash(final ImagePlus image) throws IOException {
        if (!image.lockSilently()) throw new IOException("Wait for the image to finish editing before saving a training example");
        try {
            if (image.changes) throw new IOException("This source image has unsaved pixel edits; reopen the original before training");
            final ImageStack stack = image.getStack();
            final String fileSignature = sourceFileSignature(image);
            final SourceDigest cached;
            synchronized (SOURCE_DIGESTS) { cached = SOURCE_DIGESTS.get(image); }
            if (cached != null && cached.matches(image)) return cached.sha256();
            final MessageDigest digest = sha256Digest();
            updateInt(digest, image.getWidth());
            updateInt(digest, image.getHeight());
            updateInt(digest, image.getNChannels());
            updateInt(digest, image.getNSlices());
            updateInt(digest, image.getNFrames());
            updateInt(digest, image.getBitDepth());
            final Calibration calibration = image.getCalibration();
            updateText(digest, calibration.getUnit());
            updateDouble(digest, calibration.pixelWidth);
            updateDouble(digest, calibration.pixelHeight);
            updateDouble(digest, calibration.pixelDepth);
            final byte[] scratch = new byte[64 * 1024];
            for (int frame = 1; frame <= image.getNFrames(); frame++) {
                for (int z = 1; z <= image.getNSlices(); z++) {
                    for (int channel = 1; channel <= image.getNChannels(); channel++) {
                        updateInt(digest, channel);
                        updateInt(digest, z);
                        updateInt(digest, frame);
                        final Object pixels = stack.getProcessor(image.getStackIndex(channel, z, frame)).getPixels();
                        updatePixels(digest, pixels, scratch);
                    }
                }
            }
            if (image.getStack() != stack || image.changes
                    || !fileSignature.equals(sourceFileSignature(image))) {
                throw new IOException("Source image changed while its training identity was being calculated");
            }
            final String hashed = java.util.HexFormat.of().formatHex(digest.digest());
            synchronized (SOURCE_DIGESTS) {
                SOURCE_DIGESTS.put(image, new SourceDigest(stack, image.getWidth(), image.getHeight(),
                        image.getNChannels(), image.getNSlices(), image.getNFrames(), image.getBitDepth(),
                        fileSignature, hashed));
            }
            return hashed;
        } finally {
            image.unlock();
        }
    }

    /** File attributes are cache invalidation hints only; no source path is saved in a detector package. */
    private static String sourceFileSignature(final ImagePlus image) {
        final FileInfo info = image.getOriginalFileInfo();
        if (info == null || info.directory == null || info.fileName == null || info.fileName.isBlank()) return "";
        try {
            final Path path = Path.of(info.directory, info.fileName).toAbsolutePath().normalize();
            final BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            return path + "|" + Objects.toString(attributes.fileKey(), "") + "|"
                    + attributes.size() + "|" + attributes.lastModifiedTime();
        } catch (final IOException | RuntimeException unavailable) {
            return "unavailable";
        }
    }

    private static String pathFreeChannelLabel(final ImagePlus image, final int channel) {
        for (final String key : List.of("channelName" + channel, "ChannelName" + channel,
                "channel" + channel, "Channel" + channel)) {
            final Object value = image.getProperty(key);
            if (!(value instanceof CharSequence || value instanceof Number || value instanceof Boolean)) continue;
            final String label = value.toString().strip();
            if (!label.isEmpty() && label.length() <= 120
                    && !label.contains("/") && !label.contains("\\")) return label;
        }
        return "channel-" + channel;
    }

    private static void updatePixels(final MessageDigest digest, final Object pixels,
            final byte[] scratch) throws IOException {
        if (pixels instanceof byte[] bytes) {
            digest.update(bytes);
            return;
        }
        if (pixels instanceof short[] shorts) {
            int offset = 0;
            for (final short value : shorts) {
                scratch[offset++] = (byte) (value >>> 8);
                scratch[offset++] = (byte) value;
                if (offset == scratch.length) { digest.update(scratch); offset = 0; }
            }
            if (offset > 0) digest.update(scratch, 0, offset);
            return;
        }
        if (pixels instanceof float[] floats) {
            final ByteBuffer buffer = ByteBuffer.wrap(scratch).order(ByteOrder.BIG_ENDIAN);
            for (final float value : floats) {
                if (buffer.remaining() < Integer.BYTES) { digest.update(scratch); buffer.clear(); }
                buffer.putInt(Float.floatToIntBits(value));
            }
            if (buffer.position() > 0) digest.update(scratch, 0, buffer.position());
            return;
        }
        if (pixels instanceof int[] ints) {
            final ByteBuffer buffer = ByteBuffer.wrap(scratch).order(ByteOrder.BIG_ENDIAN);
            for (final int value : ints) {
                if (buffer.remaining() < Integer.BYTES) { digest.update(scratch); buffer.clear(); }
                buffer.putInt(value);
            }
            if (buffer.position() > 0) digest.update(scratch, 0, buffer.position());
            return;
        }
        if (pixels instanceof double[] doubles) {
            final ByteBuffer buffer = ByteBuffer.wrap(scratch).order(ByteOrder.BIG_ENDIAN);
            for (final double value : doubles) {
                if (buffer.remaining() < Long.BYTES) { digest.update(scratch); buffer.clear(); }
                buffer.putLong(Double.doubleToLongBits(value));
            }
            if (buffer.position() > 0) digest.update(scratch, 0, buffer.position());
            return;
        }
        throw new IOException("Image pixel type cannot be fingerprinted safely");
    }

    private static CropBounds cropBounds(final ImagePlus image, final CellsEngine.Settings settings,
            final CellsEngine.Candidate candidate, final DetectorLibrary.Calibration calibration) {
        final int width = Math.min(image.getWidth(), clamp((int) Math.ceil(
                settings.maxDiameterMicrons() / calibration.pixelWidth() * 4.0), 32, 256));
        final int height = Math.min(image.getHeight(), clamp((int) Math.ceil(
                settings.maxDiameterMicrons() / calibration.pixelHeight() * 4.0), 32, 256));
        final int x = clamp((int) Math.floor(candidate.x() - width / 2.0), 0, image.getWidth() - width);
        final int y = clamp((int) Math.floor(candidate.y() - height / 2.0), 0, image.getHeight() - height);
        int firstZ = settings.firstZ();
        int lastZ = settings.lastZ();
        if (lastZ > firstZ && calibration.pixelDepth() != null) {
            final int radius = Math.max(1, (int) Math.ceil(settings.maxDiameterMicrons() / calibration.pixelDepth()));
            firstZ = Math.max(firstZ, candidate.z() - radius);
            lastZ = Math.min(lastZ, candidate.z() + radius);
        }
        return new CropBounds(x, y, width, height, firstZ, lastZ);
    }

    private record CropBounds(int x, int y, int width, int height, int firstZ, int lastZ) { }

    private static byte[] cropTiff(final ImagePlus image, final CropBounds bounds,
            final int frame) throws IOException {
        final Path file = Files.createTempFile("atlasalign-cell-example-", ".tif");
        if (!image.lockSilently()) {
            Files.deleteIfExists(file);
            throw new IOException("Wait for the image to finish editing before saving a training example");
        }
        ImagePlus cropImage = null;
        try {
            if (image.changes) throw new IOException("This source image has unsaved pixel edits; reopen the original before training");
            final ImageStack sourceStack = image.getStack();
            final ImageStack cropStack = new ImageStack(bounds.width(), bounds.height());
            for (int z = bounds.firstZ(); z <= bounds.lastZ(); z++) {
                for (int channel = 1; channel <= image.getNChannels(); channel++) {
                    final ImageProcessor source = sourceStack.getProcessor(
                            image.getStackIndex(channel, z, frame));
                    final ImageProcessor duplicate = source.duplicate();
                    duplicate.setRoi(bounds.x(), bounds.y(), bounds.width(), bounds.height());
                    final ImageProcessor cropped = duplicate.crop();
                    if (cropped.getWidth() != bounds.width() || cropped.getHeight() != bounds.height()) {
                        throw new IOException("Could not capture the exact native crop for this candidate");
                    }
                    cropStack.addSlice("C" + channel + "_Z" + z, cropped);
                }
            }
            cropImage = new ImagePlus("AtlasAlign cell example", cropStack);
            cropImage.setDimensions(image.getNChannels(), bounds.lastZ() - bounds.firstZ() + 1, 1);
            cropImage.setOpenAsHyperStack(image.getNChannels() > 1 || bounds.lastZ() > bounds.firstZ());
            cropImage.setCalibration(image.getCalibration().copy());
            final FileSaver saver = new FileSaver(cropImage);
            final boolean saved = cropImage.getStackSize() > 1
                    ? saver.saveAsTiffStack(file.toString()) : saver.saveAsTiff(file.toString());
            if (!saved || Files.size(file) == 0 || Files.size(file) > DetectorLibrary.MAXIMUM_EXAMPLE_CROP_BYTES) {
                throw new IOException("Could not save a bounded raw TIFF training crop");
            }
            if (image.getStack() != sourceStack || image.changes) {
                throw new IOException("Source image changed while the training crop was being captured");
            }
            return Files.readAllBytes(file);
        } finally {
            try {
                if (cropImage != null) cropImage.close();
            } finally {
                image.unlock();
                Files.deleteIfExists(file);
            }
        }
    }

    private static CropShape cropShape(final Path tiff) throws IOException {
        final ImagePlus image = new Opener().openImage(tiff.toString());
        if (image == null) throw new IOException("Embedded training crop is not a readable TIFF image");
        try {
            return new CropShape(image.getWidth(), image.getHeight(), image.getNSlices());
        } finally {
            image.close();
        }
    }

    private static DetectorLibrary.ReviewLabel reviewLabel(final CellsWorkflow.Decision decision) {
        return switch (decision) {
            case CELL -> DetectorLibrary.ReviewLabel.ACCEPTED;
            case REJECT -> DetectorLibrary.ReviewLabel.REJECTED;
            case AUTO, UNSURE -> DetectorLibrary.ReviewLabel.UNSURE;
        };
    }

    private static String decisionName(final CellsWorkflow.Decision decision) {
        return decision == CellsWorkflow.Decision.AUTO ? "auto-candidate" : decision.name().toLowerCase(Locale.ROOT);
    }

    private static CellsWorkflow.Decision decision(final DetectorLibrary.ExampleAnnotation annotation) {
        if (annotation.className().equals("auto-candidate")) return CellsWorkflow.Decision.AUTO;
        return switch (annotation.label()) {
            case ACCEPTED -> CellsWorkflow.Decision.CELL;
            case REJECTED -> CellsWorkflow.Decision.REJECT;
            case UNSURE -> CellsWorkflow.Decision.UNSURE;
        };
    }

    private static int numericId(final String id) throws IOException {
        if (!id.startsWith("point-")) throw new IOException("Saved cell example has an invalid candidate ID");
        try { return Integer.parseInt(id.substring("point-".length())); }
        catch (final NumberFormatException error) { throw new IOException("Saved cell example has an invalid candidate ID", error); }
    }

    private static List<Double> boxed(final double[] values) {
        final List<Double> result = new ArrayList<>(values.length);
        for (final double value : values) result.add(value);
        return List.copyOf(result);
    }

    private static double[] doubles(final List<Double> values) {
        final double[] result = new double[values.size()];
        for (int i = 0; i < values.size(); i++) result[i] = values.get(i);
        return result;
    }

    private static int exactPixel(final double value) throws IOException {
        if (!Double.isFinite(value) || value != Math.rint(value) || value > Integer.MAX_VALUE) {
            throw new IOException("Saved training crop origin is not an integer source pixel");
        }
        return (int) value;
    }

    private static int clamp(final int value, final int minimum, final int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static MessageDigest sha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (final NoSuchAlgorithmException error) { throw new IllegalStateException("SHA-256 is required", error); }
    }

    private static void updateInt(final MessageDigest digest, final int value) {
        digest.update((byte) (value >>> 24)); digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8)); digest.update((byte) value);
    }

    private static void updateDouble(final MessageDigest digest, final double value) {
        final long bits = Double.doubleToLongBits(value);
        for (int shift = 56; shift >= 0; shift -= 8) digest.update((byte) (bits >>> shift));
    }

    private static void updateText(final MessageDigest digest, final String value) {
        final byte[] bytes = Objects.toString(value, "").getBytes(StandardCharsets.UTF_8);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static String requiredText(final String value, final String label, final int limit) throws IOException {
        final String checked = Objects.requireNonNullElse(value, "").strip();
        if (checked.isEmpty() || checked.length() > limit
                || checked.chars().anyMatch(Character::isISOControl)) {
            throw new IOException(label + " must be non-empty text within " + limit + " characters");
        }
        return checked;
    }
}
