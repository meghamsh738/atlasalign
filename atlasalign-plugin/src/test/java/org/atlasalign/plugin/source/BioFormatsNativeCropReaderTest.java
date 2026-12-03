package org.atlasalign.plugin.source;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ij.ImagePlus;
import ij.io.FileInfo;
import ij.measure.Calibration;
import ij.process.ColorProcessor;
import ij.process.ShortProcessor;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.application.export.SourcePixelReader.UnsignedShortBlock;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.batch.BatchReviewItem;
import org.atlasalign.plugin.batch.BatchReviewStatus;
import org.atlasalign.plugin.batch.BatchSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import loci.formats.FormatTools;
import loci.formats.IFormatReader;

class BioFormatsNativeCropReaderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void readsExactUnsignedNativePixelsFromTheMappedAndClippedSection() throws Exception {
        final short[] reviewedPixels = {11, 12, 13, 21, 22, 23};
        final short[] nativePixels = {
                (short) 40000, (short) 40001, (short) 40002, (short) 40003, (short) 40004,
                (short) 40005, (short) 40006, (short) 40007, (short) 40008, (short) 40009,
                (short) 40010, (short) 40011, (short) 40012, (short) 40013, (short) 40014
        };
        final ImagePlus source = sourceImage("slide.vsi", 3, 2,
                reviewedPixels, 2.0, 3.0);
        final BatchReviewItem item = item(source, 1, 0, 2, 2);
        final PyramidReader stub = new PyramidReader(
                reviewedPixels, nativePixels, "CellSens VSI");

        try (BioFormatsNativeCropReader reader =
                BioFormatsNativeCropReader.open(item, stub.proxy())) {
            assertEquals(1, reader.mapping().reviewedResolutionIndex());
            assertEquals(0, reader.mapping().nativeResolutionIndex());
            assertEquals(2.0, reader.mapping().scaleX());
            assertEquals(0.5, reader.mapping().offsetX());
            assertEquals(new Bounds(2, 0, 3, 3), reader.nativeSectionBounds());

            final var snapshot = reader.sectionReader().snapshot();
            assertEquals(3, snapshot.metadata().width());
            assertEquals(3, snapshot.metadata().height());
            assertEquals(1.0, snapshot.metadata().calibration().pixelWidth());
            assertEquals(1.5, snapshot.metadata().calibration().pixelHeight());
            assertEquals("micron", snapshot.metadata().calibration().spatialUnit());

            final UnsignedShortBlock pixels = assertInstanceOf(
                    UnsignedShortBlock.class,
                    reader.sectionReader().readPlane(1, 1, 1,
                            new Bounds(0, 0, 3, 3)));
            // These are native source values. The displayed pyramid values above
            // are not treated as point samples of the higher-resolution image.
            assertArrayEquals(new short[]{
                    (short) 40002, (short) 40003, (short) 40004,
                    (short) 40007, (short) 40008, (short) 40009,
                    (short) 40012, (short) 40013, (short) 40014
            }, pixels.pixels());
        }
        assertTrue(stub.readerClosed());
    }

    @Test
    void rejectsWhenFilePixelsDoNotMatchTheImageFijiReviewed() throws Exception {
        final short[] reviewedPixels = {11, 12, 13, 21, 22, 23};
        final short[] changedPixels = {11, 12, 14, 21, 22, 23};
        final short[] nativePixels = new short[15];
        final ImagePlus source = sourceImage("changed.vsi", 3, 2,
                reviewedPixels, 2.0, 2.0);
        final BatchReviewItem item = item(source, 0, 0, 3, 2);
        final PyramidReader stub = new PyramidReader(
                changedPixels, nativePixels, "CellSens VSI");

        final IOException failure = assertThrows(IOException.class,
                () -> BioFormatsNativeCropReader.open(item, stub.proxy()));
        assertTrue(failure.getMessage().contains("raw pixels do not match"));
        assertTrue(stub.readerClosed());
    }

    @Test
    void rejectsUnverifiedNonCellSensPyramidMapping() throws Exception {
        final short[] reviewedPixels = {11, 12, 13, 21, 22, 23};
        final short[] nativePixels = new short[15];
        final ImagePlus source = sourceImage("pyramid.ome.tif", 3, 2,
                reviewedPixels, 2.0, 2.0);
        final BatchReviewItem item = item(source, 0, 0, 3, 2);
        final PyramidReader stub = new PyramidReader(
                reviewedPixels, nativePixels, "OME-TIFF");

        final IOException failure = assertThrows(IOException.class,
                () -> BioFormatsNativeCropReader.open(item, stub.proxy()));
        assertTrue(failure.getMessage().contains("has not been verified"));
        assertTrue(stub.readerClosed());
    }

    @Test
    void rejectsRgbMacroBeforeOpeningTheOriginalFile() throws Exception {
        final ImagePlus source = new ImagePlus("macro", new ColorProcessor(
                3, 2, new int[]{1, 2, 3, 4, 5, 6}));
        attachPath(source, "macro.tif");
        source.setProperty("Series", 0);
        final SourceImageSnapshot snapshot = new ImagePlusSourceImage(source).snapshot();
        final BatchSection section = section(source, snapshot, 0, 0, 3, 2);
        final BatchReviewItem item = new BatchReviewItem(source, snapshot, section);
        final PyramidReader stub = new PyramidReader(
                new short[6], new short[15], "CellSens VSI");

        final IOException failure = assertThrows(IOException.class,
                () -> BioFormatsNativeCropReader.open(item, stub.proxy()));
        assertTrue(failure.getMessage().contains("RGB or indexed-color"));
        assertFalse(stub.readerWasOpened());
    }

    @Test
    void reportsAnImagePlusThatChangedAfterQueueCreation() throws Exception {
        final short[] reviewedPixels = {11, 12, 13, 21, 22, 23};
        final ImagePlus source = sourceImage("edited.vsi", 3, 2,
                reviewedPixels, 2.0, 2.0);
        final BatchReviewItem original = item(source, 0, 0, 3, 2);
        source.getProcessor().set(0, 99);
        final PyramidReader stub = new PyramidReader(
                reviewedPixels, new short[15], "CellSens VSI");

        final IOException failure = assertThrows(IOException.class,
                () -> BioFormatsNativeCropReader.open(original, stub.proxy()));
        assertTrue(failure.getMessage().contains("source changed"));
        assertFalse(stub.readerWasOpened());
    }

    private ImagePlus sourceImage(
            final String fileName,
            final int width,
            final int height,
            final short[] pixels,
            final double pixelWidth,
            final double pixelHeight) throws IOException {
        final ImagePlus image = new ImagePlus("reviewed source",
                new ShortProcessor(width, height, pixels.clone(), null));
        final Calibration calibration = image.getCalibration();
        calibration.pixelWidth = pixelWidth;
        calibration.pixelHeight = pixelHeight;
        calibration.setUnit("micron");
        image.setCalibration(calibration);
        image.setProperty("Series", 0);
        attachPath(image, fileName);
        return image;
    }

    private void attachPath(final ImagePlus image, final String fileName)
            throws IOException {
        final Path originalFile = temporaryDirectory.resolve(fileName);
        Files.write(originalFile, new byte[]{0});
        final FileInfo fileInfo = new FileInfo();
        fileInfo.directory = temporaryDirectory.toString() + java.io.File.separator;
        fileInfo.fileName = fileName;
        image.setFileInfo(fileInfo);
    }

    private static BatchReviewItem item(
            final ImagePlus source,
            final int minimumX,
            final int minimumY,
            final int width,
            final int height) {
        final SourceImageSnapshot snapshot = new ImagePlusSourceImage(source).snapshot();
        final BatchSection section = section(source, snapshot,
                minimumX, minimumY, width, height);
        return new BatchReviewItem(source, snapshot, section);
    }

    private static BatchSection section(
            final ImagePlus source,
            final SourceImageSnapshot snapshot,
            final int minimumX,
            final int minimumY,
            final int width,
            final int height) {
        return new BatchSection("section", "section", source.getTitle(),
                snapshot.pixelSha256(), source.getWidth(), source.getHeight(),
                minimumX, minimumY, width, height,
                List.of(new Point2D(minimumX, minimumY),
                        new Point2D(minimumX + width - 1, minimumY),
                        new Point2D(minimumX + width - 1,
                                minimumY + height - 1),
                        new Point2D(minimumX, minimumY + height - 1)),
                264, BatchReviewStatus.PENDING, "");
    }

    private static final class PyramidReader implements InvocationHandler {
        private final short[] reviewedPixels;
        private final short[] nativePixels;
        private final String format;
        private IFormatReader proxy;
        private Object metadataStore;
        private int resolution;
        private boolean readerClosed;
        private boolean readerWasOpened;

        PyramidReader(
                final short[] reviewedPixels,
                final short[] nativePixels,
                final String format) {
            this.reviewedPixels = reviewedPixels.clone();
            this.nativePixels = nativePixels.clone();
            this.format = format;
        }

        IFormatReader proxy() {
            proxy = (IFormatReader) Proxy.newProxyInstance(
                    IFormatReader.class.getClassLoader(),
                    new Class<?>[]{IFormatReader.class}, this);
            return proxy;
        }

        boolean readerClosed() { return readerClosed; }
        boolean readerWasOpened() { return readerWasOpened; }

        @Override
        public Object invoke(
                final Object ignored,
                final Method method,
                final Object[] arguments) throws Throwable {
            final String name = method.getName();
            final Object[] args = arguments == null ? new Object[0] : arguments;
            return switch (name) {
                case "setId" -> { readerWasOpened = true; yield null; }
                case "setMetadataStore" -> { metadataStore = args[0]; yield null; }
                case "getMetadataStore" -> metadataStore;
                case "setFlattenedResolutions", "setNormalized", "setSeries" -> null;
                case "setResolution" -> { resolution = (int) args[0]; yield null; }
                case "getResolution" -> resolution;
                case "getSeries" -> 0;
                case "getSeriesCount" -> 1;
                case "getResolutionCount" -> format.contains("CellSens") ? 2 : 2;
                case "getFormat" -> format;
                case "getCurrentFile" -> "synthetic-source";
                case "getSizeX" -> resolution == 0 ? 5 : 3;
                case "getSizeY" -> resolution == 0 ? 3 : 2;
                case "getSizeC", "getSizeZ", "getSizeT" -> 1;
                case "getImageCount" -> 1;
                case "getPixelType" -> FormatTools.UINT16;
                case "getBitsPerPixel" -> 16;
                case "isLittleEndian" -> true;
                case "isRGB", "isIndexed", "isThumbnailSeries" -> false;
                case "getIndex" -> 0;
                case "openBytes" -> readBytes(args);
                case "close", "close(boolean)" -> { readerClosed = true; yield null; }
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "Synthetic CellSens pyramid reader";
                case "equals" -> proxy == args[0];
                default -> defaultValue(method.getReturnType());
            };
        }

        private byte[] readBytes(final Object[] args) {
            if (args.length != 5) throw new AssertionError(
                    "Unexpected Bio-Formats openBytes overload");
            final int x = (int) args[1];
            final int y = (int) args[2];
            final int width = (int) args[3];
            final int height = (int) args[4];
            final short[] pixels = resolution == 0 ? nativePixels : reviewedPixels;
            final int sourceWidth = resolution == 0 ? 5 : 3;
            final byte[] result = new byte[width * height * 2];
            int out = 0;
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width; column++) {
                    final int value = pixels[(y + row) * sourceWidth + x + column]
                            & 0xffff;
                    result[out++] = (byte) value;
                    result[out++] = (byte) (value >>> 8);
                }
            }
            return result;
        }

        private static Object defaultValue(final Class<?> returnType) {
            if (returnType == boolean.class) return false;
            if (returnType == byte.class) return (byte) 0;
            if (returnType == short.class) return (short) 0;
            if (returnType == int.class) return 0;
            if (returnType == long.class) return 0L;
            if (returnType == float.class) return 0f;
            if (returnType == double.class) return 0d;
            if (returnType == char.class) return (char) 0;
            return null;
        }
    }
}
