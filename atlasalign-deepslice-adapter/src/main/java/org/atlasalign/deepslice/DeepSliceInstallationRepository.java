package org.atlasalign.deepslice;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Opens an external DeepSlice runtime only after verifying its trusted
 * inventory and every installed file.
 */
public final class DeepSliceInstallationRepository {

    public static final String MANIFEST_FILENAME =
            "installation-manifest.json";
    private static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;
    private static final int MAX_INVENTORY_DIAGNOSTICS = 8;

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private DeepSliceReleaseDescriptor parsedRelease;
    private DeepSliceInstallationManifest parsedManifest;

    public VerifiedDeepSliceInstallation open(
            final Path installationDirectory,
            final DeepSliceReleaseDescriptor descriptor) {
        Objects.requireNonNull(
                installationDirectory, "installationDirectory");
        Objects.requireNonNull(descriptor, "descriptor");
        requireProtocolV2(descriptor.protocolVersion(), "release descriptor");
        final Path root = installationDirectory
                .toAbsolutePath().normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(root)
                || !sameRealPath(root)) {
            throw new DeepSliceAdapterException(
                    "DeepSlice installation root is missing or unsafe");
        }
        final Path manifestPath = root.resolve(MANIFEST_FILENAME);
        final byte[] trustedManifest =
                readTrustedManifest(manifestPath, descriptor);
        final DeepSliceInstallationManifest manifest =
                manifestForRelease(trustedManifest, descriptor);
        requireProtocolV2(manifest.protocolVersion(), "installation manifest");
        verifyDescriptor(manifest, descriptor);
        verifyCompleteInventory(root, manifest);
        final Path python = expectedPath(
                root,
                manifest.asset(DeepSliceAssetRole.PYTHON_EXECUTABLE));
        final Path worker = expectedPath(
                root,
                manifest.asset(DeepSliceAssetRole.WORKER_SCRIPT));
        if (!Files.isExecutable(python)) {
            throw new DeepSliceAdapterException(
                    "Verified DeepSlice Python is not executable");
        }
        return new VerifiedDeepSliceInstallation(
                root, manifest, python, worker);
    }

    public static String hostPlatformArchitecture() {
        return normalizePlatform(System.getProperty("os.name"))
                + "-" + normalizePlatform(System.getProperty("os.arch"));
    }

    private static void requireProtocolV2(
            final int protocolVersion, final String subject) {
        if (protocolVersion != DeepSliceProcessBridge.PROTOCOL_VERSION) {
            throw new DeepSliceAdapterException(
                    "DeepSlice " + subject + " must use protocol v"
                            + DeepSliceProcessBridge.PROTOCOL_VERSION);
        }
    }

    private static String normalizePlatform(final String value) {
        return value.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
    }

    private static boolean sameRealPath(final Path path) {
        try {
            return path.toRealPath().equals(path);
        } catch (final IOException error) {
            return false;
        }
    }

    private static byte[] readTrustedManifest(
            final Path manifestPath,
            final DeepSliceReleaseDescriptor descriptor) {
        if (!Files.isRegularFile(
                manifestPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(manifestPath)) {
            throw new DeepSliceAdapterException(
                    "DeepSlice installation manifest is missing or unsafe");
        }
        try {
            if (descriptor.manifestSizeBytes() > MAX_MANIFEST_BYTES
                    || Files.size(manifestPath)
                    != descriptor.manifestSizeBytes()) {
                throw new DeepSliceAdapterException(
                        "DeepSlice installation manifest is not trusted");
            }
            final byte[] bytes = Files.readAllBytes(manifestPath);
            if (bytes.length != descriptor.manifestSizeBytes()
                    || !DeepSliceIntegrity.sha256(bytes).equals(
                    descriptor.manifestSha256())) {
                throw new DeepSliceAdapterException(
                        "DeepSlice installation manifest is not trusted");
            }
            return bytes;
        } catch (final IOException error) {
            throw new DeepSliceAdapterException(
                    "Could not verify DeepSlice installation manifest",
                    error);
        }
    }

    // The bytes are checked against the pinned digest on every visit. Only
    // parsing that same immutable inventory can be reused across visits.
    private synchronized DeepSliceInstallationManifest manifestForRelease(
            final byte[] bytes, final DeepSliceReleaseDescriptor descriptor) {
        if (!descriptor.equals(parsedRelease)) {
            parsedManifest = readManifest(bytes);
            parsedRelease = descriptor;
        }
        return parsedManifest;
    }

    private static DeepSliceInstallationManifest readManifest(
            final byte[] bytes) {
        try {
            return MAPPER.readValue(
                    bytes, DeepSliceInstallationManifest.class);
        } catch (final IOException | IllegalArgumentException error) {
            throw new DeepSliceAdapterException(
                    "Could not read DeepSlice installation manifest",
                    error);
        }
    }

    private static void verifyDescriptor(
            final DeepSliceInstallationManifest manifest,
            final DeepSliceReleaseDescriptor descriptor) {
        if (manifest.protocolVersion() != descriptor.protocolVersion()
                || !manifest.pythonVersion().equals(
                descriptor.pythonVersion())
                || !manifest.deepSliceVersion().equals(
                descriptor.deepSliceVersion())
                || !manifest.tensorflowVersion().equals(
                descriptor.tensorflowVersion())
                || !manifest.modelRelease().equals(
                descriptor.modelRelease())
                || !manifest.platformArchitecture().equals(
                descriptor.platformArchitecture())
                || !manifest.platformArchitecture().equals(
                hostPlatformArchitecture())) {
            throw new DeepSliceAdapterException(
                    "DeepSlice installation release or platform mismatch");
        }
    }

    private static void verifyCompleteInventory(
            final Path root,
            final DeepSliceInstallationManifest manifest) {
        final Set<Path> expected = new HashSet<>();
        for (final DeepSliceFileAsset asset : manifest.assets()) {
            expected.add(expectedPath(root, asset));
        }
        final Map<Path, BasicFileAttributes> actual = new HashMap<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(
                        final Path path, final BasicFileAttributes attributes) {
                    if (!attributes.isRegularFile()) {
                        throw new DeepSliceAdapterException(
                                "DeepSlice installation contains an unsafe entry: " + path);
                    }
                    actual.put(path, attributes);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (final IOException error) {
            throw new DeepSliceAdapterException(
                    "Could not inventory DeepSlice installation", error);
        }
        actual.remove(root.resolve(MANIFEST_FILENAME));
        if (!actual.keySet().equals(expected)) {
            throw new DeepSliceAdapterException(
                    inventoryMismatch(root, expected, actual.keySet()));
        }
        final Set<Object> fileKeys = new HashSet<>();
        for (final var entry : actual.entrySet()) {
            final Object id = entry.getValue().fileKey();
            if (id != null && !fileKeys.add(id)) {
                throw new DeepSliceAdapterException(
                        "DeepSlice inventory aliases one physical file");
            }
        }
        final List<DeepSliceFileAsset> assets = manifest.assets();
        final int workers = Math.min(4, Math.min(assets.size(),
                Runtime.getRuntime().availableProcessors()));
        final List<Callable<Void>> checks = new ArrayList<>();
        for (int first = 0; first < workers; first++) {
            final int offset = first;
            checks.add(() -> {
                final byte[] buffer = new byte[64 * 1024];
                for (int i = offset; i < assets.size(); i += workers) {
                    final DeepSliceFileAsset asset = assets.get(i);
                    final Path path = expectedPath(root, asset);
                    verifyAsset(path, asset, actual.get(path), buffer);
                }
                return null;
            });
        }
        final ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            for (final Future<Void> check : pool.invokeAll(checks)) {
                check.get();
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DeepSliceAdapterException("DeepSlice verification interrupted", interrupted);
        } catch (final ExecutionException failure) {
            if (failure.getCause() instanceof DeepSliceAdapterException invalid) {
                throw invalid;
            }
            throw new DeepSliceAdapterException("Could not verify DeepSlice files", failure.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    private static Path expectedPath(
            final Path root,
            final DeepSliceFileAsset asset) {
        final Path path = root.resolve(asset.relativePath()).normalize();
        if (!path.startsWith(root)) {
            throw new DeepSliceAdapterException(
                    "DeepSlice asset escaped its root: "
                            + asset.relativePath());
        }
        return path.toAbsolutePath().normalize();
    }

    private static String inventoryMismatch(
            final Path root,
            final Set<Path> expected,
            final Set<Path> actual) {
        final Set<Path> missing = new HashSet<>(expected);
        missing.removeAll(actual);
        final Set<Path> extra = new HashSet<>(actual);
        extra.removeAll(expected);
        return "DeepSlice installation inventory mismatch; missing="
                + summarizedRelativePaths(root, missing)
                + "; extra=" + summarizedRelativePaths(root, extra);
    }

    private static String summarizedRelativePaths(
            final Path root,
            final Set<Path> paths) {
        final List<String> sorted = paths.stream()
                .map(root::relativize)
                .map(Path::toString)
                .map(DeepSliceInstallationRepository::escapeControls)
                .sorted()
                .toList();
        final List<String> shown = sorted.stream()
                .limit(MAX_INVENTORY_DIAGNOSTICS)
                .toList();
        return shown + (sorted.size() > shown.size()
                ? " (and " + (sorted.size() - shown.size()) + " more)"
                : "");
    }

    private static String escapeControls(final String value) {
        final StringBuilder escaped = new StringBuilder(value.length());
        value.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)) {
                escaped.append(String.format(
                        java.util.Locale.ROOT,
                        "\\u%04x",
                        codePoint));
            } else {
                escaped.appendCodePoint(codePoint);
            }
        });
        return escaped.toString();
    }

    private static void rejectHardLinks(final Path path) throws IOException {
        try {
            final Object links = Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
            if (links instanceof Number number && number.longValue() != 1) {
                throw new DeepSliceAdapterException("DeepSlice asset has unsafe hard links");
            }
        } catch (final UnsupportedOperationException ignored) {
            // File identity still detects aliases inside the inventory.
        }
    }

    private static void verifyAsset(
            final Path path, final DeepSliceFileAsset asset,
            final BasicFileAttributes attributes, final byte[] buffer) {
        if (!sameRealPath(path)) {
            throw new DeepSliceAdapterException(
                    "DeepSlice asset is missing or unsafe: " + asset.relativePath());
        }
        try {
            rejectHardLinks(path);
            if (attributes.size() != asset.sizeBytes()
                    || asset.executable() != Files.isExecutable(path)
                    || !DeepSliceIntegrity.sha256(path, buffer).equals(asset.sha256())) {
                throw new DeepSliceAdapterException(
                        "DeepSlice asset identity mismatch: " + asset.relativePath());
            }
        } catch (final IOException error) {
            throw new DeepSliceAdapterException(
                    "Could not verify DeepSlice asset: " + asset.relativePath(), error);
        }
    }
}
