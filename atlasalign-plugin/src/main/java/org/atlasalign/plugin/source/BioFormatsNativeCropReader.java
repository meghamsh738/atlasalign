package org.atlasalign.plugin.source;

import ij.ImagePlus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalInt;
import loci.formats.FormatException;
import loci.formats.FormatTools;
import loci.formats.IFormatReader;
import loci.formats.ImageReader;
import loci.formats.MetadataTools;
import loci.formats.meta.IMetadata;
import ome.units.quantity.Length;
import ome.xml.meta.MetadataRetrieve;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.application.export.SourcePixelReader.ByteBlock;
import org.atlasalign.application.export.SourcePixelReader.FloatBlock;
import org.atlasalign.application.export.SourcePixelReader.PixelBlock;
import org.atlasalign.application.export.SourcePixelReader.UnsignedShortBlock;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.core.StackPlaneLabel;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.batch.BatchReviewItem;
import org.atlasalign.plugin.project.ReviewProjectContext;

/**
 * Read-only native-resolution access for a section Fiji reviewed from a
 * Bio-Formats image. Pyramid images are linked only when their series,
 * resolution, dimensions, axes, pixel type, calibration and reviewed pixels
 * match the open ImagePlus.
 */
public final class BioFormatsNativeCropReader implements AutoCloseable {

    private static final String IMAGE_PLUS_SERIES_PROPERTY = "Series";
    private static final int HASH_STRIPE_BYTES = 4 * 1024 * 1024;
    private static final double CALIBRATION_RELATIVE_TOLERANCE = 0.01;

    private final IFormatReader reader;
    private final SourceCoordinateMapping mapping;
    private final Bounds nativeSectionBounds;
    private final SourcePixelReader sectionReader = new NativeSectionReader();
    private final Object lock = new Object();
    private final int pixelType;
    private final boolean littleEndian;
    private final SourceImageMetadata nativeMetadata;
    private SourceImageSnapshot sectionSnapshot;
    private boolean closed;

    private BioFormatsNativeCropReader(
            final IFormatReader reader,
            final SourceCoordinateMapping mapping,
            final Bounds nativeSectionBounds,
            final int pixelType,
            final boolean littleEndian,
            final SourceImageMetadata nativeMetadata) {
        this.reader = reader;
        this.mapping = mapping;
        this.nativeSectionBounds = nativeSectionBounds;
        this.pixelType = pixelType;
        this.littleEndian = littleEndian;
        this.nativeMetadata = nativeMetadata;
    }

    /** Opens the original file in a separate read-only Bio-Formats reader. */
    public static BioFormatsNativeCropReader open(final BatchReviewItem item)
            throws IOException {
        return open(item, new ImageReader());
    }

    /** Package-private reader injection keeps format edge cases testable. */
    static BioFormatsNativeCropReader open(
            final BatchReviewItem item,
            final IFormatReader reader) throws IOException {
        Objects.requireNonNull(item, "item");
        final IFormatReader openedReader = Objects.requireNonNull(reader, "reader");
        boolean success = false;
        try {
            final ImagePlus source = item.source();
            final SourceImageSnapshot verified = item.verifiedSource();
            if (!verified.equals(new ImagePlusSourceImage(source).snapshot())) {
                throw new IOException(
                        "The open source changed after the section queue was created.");
            }
            if (source.getBitDepth() == 24
                    || source.getType() == ImagePlus.COLOR_RGB
                    || source.getType() == ImagePlus.COLOR_256) {
                throw new IOException(
                        "RGB or indexed-color images cannot be counted as raw grayscale intensities. Split the image into grayscale channels first.");
            }

            final Path sourcePath = ReviewProjectContext.sourcePath(source)
                    .map(Path::of)
                    .map(Path::toAbsolutePath)
                    .map(Path::normalize)
                    .orElseThrow(() -> new IOException(
                            "The original microscope file path is unavailable; reopen the image from its original file."));
            if (!Files.isRegularFile(sourcePath)) {
                throw new IOException(
                        "The original microscope file is not accessible: "
                                + sourcePath);
            }

            final IMetadata metadata = MetadataTools.createOMEXMLMetadata();
            openedReader.setMetadataStore(metadata);
            openedReader.setFlattenedResolutions(false);
            openedReader.setNormalized(false);
            openedReader.setId(sourcePath.toString());

            final Candidate candidate = findReviewedResolution(
                    openedReader, source, verified.metadata());
            openedReader.setSeries(candidate.seriesIndex());
            openedReader.setResolution(candidate.resolutionIndex());
            if (openedReader.isRGB() || openedReader.isIndexed()) {
                throw new IOException(
                        "The selected Bio-Formats series is RGB or indexed color; raw grayscale measurement is unavailable.");
            }
            requireSupportedPixelType(openedReader.getPixelType(),
                    verified.metadata().bitDepth());
            verifyReviewedPixels(openedReader, candidate, verified);

            final int nativeResolutionIndex = 0;
            openedReader.setSeries(candidate.seriesIndex());
            openedReader.setResolution(nativeResolutionIndex);
            requireCompatibleAxes(openedReader, verified.metadata());
            requireSupportedPixelType(openedReader.getPixelType(),
                    verified.metadata().bitDepth());

            final double scaleX;
            final double scaleY;
            final SourceCoordinateMapping.Basis basis;
            if (candidate.resolutionIndex() == nativeResolutionIndex) {
                scaleX = 1.0;
                scaleY = 1.0;
                basis = SourceCoordinateMapping.Basis.NATIVE_IDENTITY;
            } else {
                final String format = Objects.toString(
                        openedReader.getFormat(), "").toLowerCase(Locale.ROOT);
                if (!format.contains("cellsens")) {
                    throw new IOException(
                            "Native mapping for this pyramid format has not been verified. Open the image at native resolution first.");
                }
                if (candidate.resolutionIndex() >= 31) {
                    throw new IOException(
                            "The CellSens pyramid level is too deep for a safe pixel-coordinate map.");
                }
                final int scale = 1 << candidate.resolutionIndex();
                scaleX = scale;
                scaleY = scale;
                requireCellSensPyramidDimensions(openedReader,
                        candidate.resolutionIndex(), scale);
                openedReader.setResolution(nativeResolutionIndex);
                basis = SourceCoordinateMapping.Basis.SAME_SERIES_PYRAMID;
            }

            final int reviewedWidth = verified.metadata().width();
            final int reviewedHeight = verified.metadata().height();
            final int nativeWidth = openedReader.getSizeX();
            final int nativeHeight = openedReader.getSizeY();
            final double offsetX = (scaleX - 1.0) / 2.0;
            final double offsetY = (scaleY - 1.0) / 2.0;
            final String evidence = "Bio-Formats " + openedReader.getFormat()
                    + "; series " + candidate.seriesIndex()
                    + "; reviewed resolution " + candidate.resolutionIndex()
                    + "; native resolution 0; centre-aligned, edge-aligned pixel footprint";
            final SourceCoordinateMapping mapping = new SourceCoordinateMapping(
                    reviewedWidth, reviewedHeight, nativeWidth, nativeHeight,
                    candidate.seriesIndex(), candidate.resolutionIndex(),
                    nativeResolutionIndex, scaleX, scaleY, offsetX, offsetY,
                    basis, evidence);
            final var section = item.section();
            final Bounds nativeSectionBounds = mapping.toNativeBounds(
                    new Bounds(section.minimumX(), section.minimumY(),
                            section.width(), section.height()));
            final CalibrationMetadata nativeCalibration = nativeCalibration(
                    openedReader, candidate.seriesIndex(),
                    verified.metadata().calibration(), scaleX, scaleY);
            final SourceImageMetadata nativeMetadata = new SourceImageMetadata(
                    nativeSectionBounds.width(), nativeSectionBounds.height(),
                    verified.metadata().channels(), verified.metadata().slices(),
                    verified.metadata().frames(), verified.metadata().bitDepth(),
                    verified.metadata().channelLabels(),
                    verified.metadata().stackPlaneLabels(), nativeCalibration);

            final BioFormatsNativeCropReader result = new BioFormatsNativeCropReader(
                    openedReader, mapping, nativeSectionBounds,
                    openedReader.getPixelType(), openedReader.isLittleEndian(),
                    nativeMetadata);
            success = true;
            return result;
        } catch (FormatException | RuntimeException failure) {
            if (failure instanceof IllegalArgumentException argument
                    && argument.getMessage() != null) {
                throw new IOException(argument.getMessage(), failure);
            }
            throw new IOException("Could not safely read the original microscope image: "
                    + usefulMessage(failure), failure);
        } finally {
            if (!success) {
                try {
                    openedReader.close();
                } catch (IOException ignored) {
                    // Preserve the mapping/read failure that explains the user's next step.
                }
            }
        }
    }

    public SourcePixelReader sectionReader() {
        return sectionReader;
    }

    public SourceCoordinateMapping mapping() {
        return mapping;
    }

    public Bounds nativeSectionBounds() {
        return nativeSectionBounds;
    }

    @Override
    public void close() throws IOException {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            reader.close();
        }
    }

    private final class NativeSectionReader implements SourcePixelReader {
        @Override
        public SourceImageSnapshot snapshot() {
            synchronized (lock) {
                requireOpen();
                if (sectionSnapshot == null) {
                    sectionSnapshot = new SourceImageSnapshot(nativeMetadata,
                            hashNativeSection());
                }
                return sectionSnapshot;
            }
        }

        @Override
        public PixelBlock readPlane(
                final int oneBasedChannel,
                final int oneBasedSlice,
                final int oneBasedFrame,
                final Bounds bounds) {
            synchronized (lock) {
                requireOpen();
                requireIndex(oneBasedChannel, nativeMetadata.channels(), "channel");
                requireIndex(oneBasedSlice, nativeMetadata.slices(), "slice");
                requireIndex(oneBasedFrame, nativeMetadata.frames(), "frame");
                final Bounds checked = requireSectionBounds(bounds);
                final int stackPlane = reader.getIndex(
                        oneBasedSlice - 1, oneBasedChannel - 1,
                        oneBasedFrame - 1);
                final byte[] bytes = readNativeBytes(stackPlane,
                        checked.minimumX() + nativeSectionBounds.minimumX(),
                        checked.minimumY() + nativeSectionBounds.minimumY(),
                        checked.width(), checked.height());
                return decode(bytes, checked.width(), checked.height(),
                        pixelType, littleEndian);
            }
        }

        private String hashNativeSection() {
            final MessageDigest digest = sha256();
            for (int frame = 0; frame < nativeMetadata.frames(); frame++) {
                for (int slice = 0; slice < nativeMetadata.slices(); slice++) {
                    for (int channel = 0; channel < nativeMetadata.channels(); channel++) {
                        final int plane = reader.getIndex(slice, channel, frame);
                        hashRectangle(digest, plane, nativeSectionBounds);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    private Bounds requireSectionBounds(final Bounds value) {
        final Bounds checked = Objects.requireNonNull(value, "bounds");
        if (checked.maximumXExclusive() > nativeSectionBounds.width()
                || checked.maximumYExclusive() > nativeSectionBounds.height()) {
            throw new IllegalArgumentException(
                    "Requested source crop is outside the native section");
        }
        return checked;
    }

    private byte[] readNativeBytes(
            final int plane,
            final int x,
            final int y,
            final int width,
            final int height) {
        if (width <= 0 || height <= 0 || x < 0 || y < 0
                || (long) x + width > mapping.nativeWidth()
                || (long) y + height > mapping.nativeHeight()) {
            throw new IllegalArgumentException(
                    "Requested native pixel crop is outside the source image");
        }
        final int bytesPerPixel = FormatTools.getBytesPerPixel(pixelType);
        final int expectedBytes;
        try {
            expectedBytes = Math.multiplyExact(
                    Math.multiplyExact(width, height), bytesPerPixel);
        } catch (ArithmeticException tooLarge) {
            throw new IllegalArgumentException(
                    "Requested native pixel crop is too large to read as one block",
                    tooLarge);
        }
        try {
            final byte[] bytes = reader.openBytes(plane, x, y, width, height);
            if (bytes == null || bytes.length != expectedBytes) {
                throw new IllegalArgumentException(
                        "Bio-Formats returned an incomplete native pixel block");
            }
            return bytes;
        } catch (FormatException | IOException failure) {
            throw new IllegalStateException(
                    "Could not read the requested native microscope pixels", failure);
        }
    }

    private void hashRectangle(
            final MessageDigest digest,
            final int plane,
            final Bounds bounds) {
        final int bytesPerPixel = FormatTools.getBytesPerPixel(pixelType);
        final int rowBytes = Math.multiplyExact(bounds.width(), bytesPerPixel);
        final int stripeRows = Math.max(1, HASH_STRIPE_BYTES / rowBytes);
        for (int row = 0; row < bounds.height(); row += stripeRows) {
            final int height = Math.min(stripeRows, bounds.height() - row);
            final byte[] bytes = readNativeBytes(plane,
                    bounds.minimumX(), bounds.minimumY() + row,
                    bounds.width(), height);
            updateCanonical(digest, bytes, pixelType, littleEndian);
        }
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException(
                "The native microscope reader is closed");
    }

    private static Candidate findReviewedResolution(
            final IFormatReader reader,
            final ImagePlus source,
            final SourceImageMetadata metadata) throws IOException {
        final OptionalInt selectedSeries = seriesProperty(source);
        if (selectedSeries.isPresent()
                && selectedSeries.getAsInt() >= reader.getSeriesCount()) {
            throw new IOException(
                    "The series opened in Fiji is not present in the original file.");
        }
        final List<Candidate> matches = new ArrayList<>();
        for (int series = 0; series < reader.getSeriesCount(); series++) {
            if (selectedSeries.isPresent()
                    && selectedSeries.getAsInt() != series) continue;
            reader.setSeries(series);
            final int resolutionCount = reader.getResolutionCount();
            for (int resolution = 0; resolution < resolutionCount; resolution++) {
                reader.setResolution(resolution);
                if (reader.getSizeX() != metadata.width()
                        || reader.getSizeY() != metadata.height()
                        || reader.getSizeC() != metadata.channels()
                        || reader.getSizeZ() != metadata.slices()
                        || reader.getSizeT() != metadata.frames()
                        || pixelDepth(reader.getPixelType()) != metadata.bitDepth()
                        || reader.isThumbnailSeries()) continue;
                matches.add(new Candidate(series, resolution,
                        reader.getSizeX(), reader.getSizeY(),
                        reader.getSizeZ(), reader.getSizeC(),
                        reader.getSizeT(), reader.getPixelType()));
            }
        }
        if (matches.isEmpty()) {
            throw new IOException(
                    "No original-file series and resolution match the image Fiji reviewed. Reopen the original file and try again.");
        }
        if (matches.size() != 1) {
            throw new IOException(
                    "More than one original-file series or resolution matches the open image. The native source is ambiguous, so counting was stopped.");
        }
        final Candidate match = matches.get(0);
        reader.setSeries(match.seriesIndex());
        reader.setResolution(match.resolutionIndex());
        if (reader.isRGB() || reader.isIndexed()) {
            throw new IOException(
                    "The matching Bio-Formats image is RGB or indexed color; raw grayscale measurement is unavailable.");
        }
        requireSupportedPixelType(reader.getPixelType(), metadata.bitDepth());
        return match;
    }

    private static OptionalInt seriesProperty(final ImagePlus source)
            throws IOException {
        final Object value = source.getProperty(IMAGE_PLUS_SERIES_PROPERTY);
        if (value == null) return OptionalInt.empty();
        try {
            if (value instanceof Number number) {
                final int series = number.intValue();
                if (number.doubleValue() != series || series < 0) {
                    throw new NumberFormatException("not a non-negative integer");
                }
                return OptionalInt.of(series);
            }
            final int series = Integer.parseInt(value.toString().trim());
            if (series < 0) throw new NumberFormatException("negative series");
            return OptionalInt.of(series);
        } catch (NumberFormatException invalid) {
            throw new IOException(
                    "The Bio-Formats series saved on the open image is invalid.",
                    invalid);
        }
    }

    private static void requireCompatibleAxes(
            final IFormatReader reader,
            final SourceImageMetadata reviewed) throws IOException {
        if (reader.isRGB() || reader.isIndexed()
                || reader.getSizeC() != reviewed.channels()
                || reader.getSizeZ() != reviewed.slices()
                || reader.getSizeT() != reviewed.frames()) {
            throw new IOException(
                    "The original file's native channels or stack planes do not match the image Fiji reviewed.");
        }
    }

    private static void requireCellSensPyramidDimensions(
            final IFormatReader reader,
            final int level,
            final int scale) throws IOException {
        final int nativeWidth = reader.getSizeX();
        final int nativeHeight = reader.getSizeY();
        reader.setResolution(level);
        final int expectedWidth = ceilDiv(nativeWidth, scale);
        final int expectedHeight = ceilDiv(nativeHeight, scale);
        if (reader.getSizeX() != expectedWidth
                || reader.getSizeY() != expectedHeight) {
            throw new IOException(
                    "The CellSens pyramid dimensions do not match its 2^level pixel footprint; native cropping was stopped.");
        }
    }

    private static int ceilDiv(final int value, final int divisor) {
        return (int) (((long) value + divisor - 1L) / divisor);
    }

    private static void requireSupportedPixelType(
            final int pixelType,
            final int imageJBitDepth) throws IOException {
        final int supportedDepth = pixelDepth(pixelType);
        if (supportedDepth == 0 || supportedDepth != imageJBitDepth) {
            throw new IOException(
                    "The original file's raw pixel type is not a supported 8-bit, unsigned 16-bit, or 32-bit float image.");
        }
    }

    private static int pixelDepth(final int pixelType) {
        return switch (pixelType) {
            case FormatTools.UINT8 -> 8;
            case FormatTools.UINT16 -> 16;
            case FormatTools.FLOAT -> 32;
            default -> 0;
        };
    }

    private static void verifyReviewedPixels(
            final IFormatReader reader,
            final Candidate candidate,
            final SourceImageSnapshot expected) throws IOException {
        final MessageDigest digest = sha256();
        final int pixelType = reader.getPixelType();
        final int bytesPerPixel = FormatTools.getBytesPerPixel(pixelType);
        final int width = candidate.width();
        final int height = candidate.height();
        final int rowBytes = Math.multiplyExact(width, bytesPerPixel);
        final int stripeRows = Math.max(1, HASH_STRIPE_BYTES / rowBytes);
        for (int frame = 0; frame < candidate.frames(); frame++) {
            for (int slice = 0; slice < candidate.slices(); slice++) {
                for (int channel = 0; channel < candidate.channels(); channel++) {
                    final int plane = reader.getIndex(slice, channel, frame);
                    for (int row = 0; row < height; row += stripeRows) {
                        final int rows = Math.min(stripeRows, height - row);
                        final byte[] pixels;
                        try {
                            pixels = reader.openBytes(plane, 0, row, width, rows);
                        } catch (FormatException | IOException failure) {
                            throw new IOException(
                                    "Could not verify the raw pixels in the opened source series.",
                                    failure);
                        }
                        final int bytesExpected = Math.multiplyExact(
                                Math.multiplyExact(width, rows), bytesPerPixel);
                        if (pixels == null || pixels.length != bytesExpected) {
                            throw new IOException(
                                    "The original file returned an incomplete pixel block while matching the opened source.");
                        }
                        updateCanonical(digest, pixels, pixelType,
                                reader.isLittleEndian());
                    }
                }
            }
        }
        final String fileSha256 = HexFormat.of().formatHex(digest.digest());
        if (!fileSha256.equals(expected.pixelSha256())) {
            throw new IOException(
                    "The original-file raw pixels do not match the image Fiji reviewed. The source series or import settings may have changed.");
        }
    }

    private static CalibrationMetadata nativeCalibration(
            final IFormatReader reader,
            final int series,
            final CalibrationMetadata reviewed,
            final double scaleX,
            final double scaleY) throws IOException {
        final MetadataRetrieve metadata = reader.getMetadataStore()
                instanceof MetadataRetrieve retrieve ? retrieve : null;
        // Some Bio-Formats readers expose a MetadataRetrieve store without
        // creating an OME Image/Pixels record for every reader series. Guard
        // the series index before querying per-image calibration; otherwise
        // a missing OME image throws IndexOutOfBoundsException instead of
        // falling back to the calibration already verified against Fiji.
        if (metadata != null && series >= 0 && series < metadata.getImageCount()) {
            final Length physicalX = metadata.getPixelsPhysicalSizeX(series);
            final Length physicalY = metadata.getPixelsPhysicalSizeY(series);
            if (validLength(physicalX) && validLength(physicalY)) {
                final double nativeWidth = physicalX.value().doubleValue();
                final double nativeHeight = physicalY.value(physicalX.unit()).doubleValue();
                final String unit = physicalX.unit().getSymbol();
                verifyCalibrationAxis(reviewed.pixelWidth(), reviewed.spatialUnit(),
                        nativeWidth, unit, scaleX, "width");
                verifyCalibrationAxis(reviewed.pixelHeight(), reviewed.spatialUnit(),
                        nativeHeight, unit, scaleY, "height");
                return new CalibrationMetadata(nativeWidth, nativeHeight,
                        reviewed.pixelDepth(), reviewed.frameInterval(), unit,
                        reviewed.timeUnit());
            }
        }
        return new CalibrationMetadata(reviewed.pixelWidth() / scaleX,
                reviewed.pixelHeight() / scaleY, reviewed.pixelDepth(),
                reviewed.frameInterval(), reviewed.spatialUnit(),
                reviewed.timeUnit());
    }

    private static boolean validLength(final Length length) {
        return length != null && length.unit() != null
                && length.value() != null
                && Double.isFinite(length.value().doubleValue())
                && length.value().doubleValue() > 0.0
                && length.unit().getSymbol() != null
                && !length.unit().getSymbol().isBlank();
    }

    private static void verifyCalibrationAxis(
            final double reviewedValue,
            final String reviewedUnit,
            final double nativeValue,
            final String nativeUnit,
            final double scale,
            final String axis) throws IOException {
        final double reviewedInMetres = toMetres(reviewedValue, reviewedUnit);
        final double nativeInMetres = toMetres(nativeValue, nativeUnit);
        if (!Double.isFinite(reviewedInMetres)
                || !Double.isFinite(nativeInMetres)
                || reviewedInMetres <= 0 || nativeInMetres <= 0) return;
        final double expected = reviewedInMetres / scale;
        final double relativeError = Math.abs(expected - nativeInMetres)
                / Math.max(expected, nativeInMetres);
        if (relativeError > CALIBRATION_RELATIVE_TOLERANCE) {
            throw new IOException(
                    "The original file's native pixel " + axis
                            + " calibration disagrees with the calibration Fiji reviewed.");
        }
    }

    private static double toMetres(final double value, final String unit) {
        if (!Double.isFinite(value)) return Double.NaN;
        final String canonical = new CalibrationMetadata(value, value, 1, 1,
                unit, "s").canonicalSpatialUnit().orElse("");
        final double multiplier = switch (canonical) {
            case "m" -> 1.0;
            case "cm" -> 1.0e-2;
            case "mm" -> 1.0e-3;
            case "µm" -> 1.0e-6;
            case "nm" -> 1.0e-9;
            case "pm" -> 1.0e-12;
            case "fm" -> 1.0e-15;
            case "Å" -> 1.0e-10;
            case "in" -> 0.0254;
            case "ft" -> 0.3048;
            default -> Double.NaN;
        };
        return value * multiplier;
    }

    private static PixelBlock decode(
            final byte[] bytes,
            final int width,
            final int height,
            final int pixelType,
            final boolean littleEndian) {
        if (pixelType == FormatTools.UINT8) {
            return new ByteBlock(width, height, bytes);
        }
        if (pixelType == FormatTools.UINT16) {
            final short[] result = new short[Math.multiplyExact(width, height)];
            for (int i = 0, offset = 0; i < result.length; i++, offset += 2) {
                final int low = bytes[offset + (littleEndian ? 0 : 1)] & 0xff;
                final int high = bytes[offset + (littleEndian ? 1 : 0)] & 0xff;
                result[i] = (short) ((high << 8) | low);
            }
            return new UnsignedShortBlock(width, height, result);
        }
        if (pixelType == FormatTools.FLOAT) {
            final float[] result = new float[Math.multiplyExact(width, height)];
            for (int i = 0, offset = 0; i < result.length; i++, offset += 4) {
                int bits = 0;
                if (littleEndian) {
                    bits = (bytes[offset + 3] & 0xff) << 24
                            | (bytes[offset + 2] & 0xff) << 16
                            | (bytes[offset + 1] & 0xff) << 8
                            | (bytes[offset] & 0xff);
                } else {
                    bits = (bytes[offset] & 0xff) << 24
                            | (bytes[offset + 1] & 0xff) << 16
                            | (bytes[offset + 2] & 0xff) << 8
                            | (bytes[offset + 3] & 0xff);
                }
                result[i] = Float.intBitsToFloat(bits);
            }
            return new FloatBlock(width, height, result);
        }
        throw new IllegalArgumentException(
                "Unsupported native Bio-Formats pixel type: " + pixelType);
    }

    private static void updateCanonical(
            final MessageDigest digest,
            final byte[] bytes,
            final int pixelType,
            final boolean littleEndian) {
        if (pixelType == FormatTools.UINT8 || !littleEndian) {
            digest.update(bytes);
            return;
        }
        final int stride = FormatTools.getBytesPerPixel(pixelType);
        for (int offset = 0; offset < bytes.length; offset += stride) {
            for (int byteIndex = stride - 1; byteIndex >= 0; byteIndex--) {
                digest.update(bytes[offset + byteIndex]);
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(
                    "Java runtime has no SHA-256 provider", impossible);
        }
    }

    private static void requireIndex(
            final int oneBased,
            final int maximum,
            final String name) {
        if (oneBased < 1 || oneBased > maximum) {
            throw new IllegalArgumentException(
                    "Source " + name + " is outside the native section");
        }
    }

    private static String usefulMessage(final Throwable failure) {
        final String message = failure.getMessage();
        return message == null || message.isBlank()
                ? failure.getClass().getSimpleName() : message;
    }

    private record Candidate(
            int seriesIndex,
            int resolutionIndex,
            int width,
            int height,
            int slices,
            int channels,
            int frames,
            int pixelType) {}
}
