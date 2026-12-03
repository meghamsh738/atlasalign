package org.atlasalign.io.imagej;

import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.ImageProcessor;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.ReadOnlySourceImage;
import org.atlasalign.application.RegistrationPreview;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.core.StackPlaneLabel;

/**
 * Read-only ImageJ 1.x source adapter. It never calls a mutating operation on
 * the source ImagePlus, its stack, processors, calibration, or display state.
 */
public final class ImagePlusSourceImage implements ReadOnlySourceImage {

    private static final int HASH_BUFFER_BYTES = 64 * 1024;
    private final ImagePlus source;

    public ImagePlusSourceImage(final ImagePlus source) {
        this.source = Objects.requireNonNull(source, "source");
        if (source.getStackSize() <= 0) {
            throw new IllegalArgumentException("The source image has no pixel planes");
        }
    }

    @Override
    public SourceImageSnapshot snapshot() {
        return new SourceImageSnapshot(readMetadata(), hashPixels(source.getStack()));
    }

    /** Exact C/Z/T-preserving crop identity without allocating or modifying an image. */
    public SourceImageSnapshot snapshotRegion(final int x, final int y,
            final int width, final int height) {
        final SourceImageMetadata metadata = readMetadata();
        if (x < 0 || y < 0 || width <= 0 || height <= 0
                || (long) x + width > metadata.width() || (long) y + height > metadata.height()) {
            throw new IllegalArgumentException("Snapshot region is outside the source image");
        }
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
        final byte[] buffer = new byte[HASH_BUFFER_BYTES];
        for (int plane = 1; plane <= source.getStackSize(); plane++) {
            final Object pixels = source.getStack().getPixels(plane);
            for (int row = y; row < y + height; row++) {
                int offset = row * metadata.width() + x;
                final int end = offset + width;
                if (pixels instanceof byte[] bytes) {
                    digest.update(bytes, offset, width);
                    continue;
                }
                final int stride = pixels instanceof short[] ? 2 : 4;
                if (!(pixels instanceof short[] || pixels instanceof int[] || pixels instanceof float[])) {
                    throw new IllegalArgumentException("Unsupported ImageJ pixel buffer");
                }
                while (offset < end) {
                    final int limit = offset + Math.min(end - offset, buffer.length / stride);
                    int count = 0;
                    while (offset < limit) {
                        final int value = pixels instanceof short[] values ? values[offset] & 0xffff
                                : pixels instanceof int[] values ? values[offset]
                                : Float.floatToRawIntBits(((float[]) pixels)[offset]);
                        offset++;
                        if (stride == 4) {
                            buffer[count++] = (byte) (value >>> 24);
                            buffer[count++] = (byte) (value >>> 16);
                        }
                        buffer[count++] = (byte) (value >>> 8);
                        buffer[count++] = (byte) value;
                    }
                    digest.update(buffer, 0, count);
                }
            }
        }
        return new SourceImageSnapshot(new SourceImageMetadata(width, height, metadata.channels(),
                metadata.slices(), metadata.frames(), metadata.bitDepth(), metadata.channelLabels(),
                metadata.stackPlaneLabels(), metadata.calibration()), HexFormat.of().formatHex(digest.digest()));
    }

    @Override
    public RegistrationPreview createPreview(
            final int oneBasedChannel,
            final int maximumDimension) {
        return createPreview(new RegistrationInput(oneBasedChannel,
                source.getZ(), source.getT()), maximumDimension);
    }

    @Override
    public RegistrationPreview createPreview(final RegistrationInput input,
            final int maximumDimension) {
        if (source.getBitDepth() == 24) {
            throw new IllegalArgumentException(
                    "Packed RGB images are not a defined registration channel; split RGB channels first");
        }
        input.validateAgainst(readMetadata());
        final int oneBasedChannel = input.channel();
        final int sourceSlice = input.slice();
        final int sourceFrame = input.frame();
        final int stackIndex =
                source.getStackIndex(oneBasedChannel, sourceSlice, sourceFrame);
        final ImageProcessor processor = source.getStack().getProcessor(stackIndex);
        final PreviewMapping mapping = PreviewMapping.bounded(
                source.getWidth(), source.getHeight(), maximumDimension);
        final float[] preview = new float[
                mapping.previewWidth() * mapping.previewHeight()];

        int outputIndex = 0;
        for (int previewY = 0; previewY < mapping.previewHeight(); previewY++) {
            for (int previewX = 0; previewX < mapping.previewWidth(); previewX++) {
                final Point2D sourcePoint =
                        mapping.previewToSource(new Point2D(previewX, previewY));
                final int sourceX = clamp(
                        (int) Math.round(sourcePoint.x()), 0, source.getWidth() - 1);
                final int sourceY = clamp(
                        (int) Math.round(sourcePoint.y()), 0, source.getHeight() - 1);
                preview[outputIndex++] = processor.getf(sourceX, sourceY);
            }
        }
        return new RegistrationPreview(
                oneBasedChannel, sourceSlice, sourceFrame, mapping, preview);
    }

    private SourceImageMetadata readMetadata() {
        final Calibration calibration = source.getCalibration();
        return new SourceImageMetadata(
                source.getWidth(),
                source.getHeight(),
                source.getNChannels(),
                source.getNSlices(),
                source.getNFrames(),
                source.getBitDepth(),
                readChannelLabels(),
                readStackPlaneLabels(),
                new CalibrationMetadata(
                        calibration.pixelWidth,
                        calibration.pixelHeight,
                        calibration.pixelDepth,
                        calibration.frameInterval,
                        calibration.getUnit(),
                        calibration.getTimeUnit()));
    }

    private List<String> readChannelLabels() {
        final List<String> labels = new ArrayList<>(source.getNChannels());
        for (int channel = 1; channel <= source.getNChannels(); channel++) {
            final int index = source.getStackIndex(channel, 1, 1);
            final String label = source.getStack().getSliceLabel(index);
            labels.add(label == null || label.isBlank() ? "Channel " + channel : label);
        }
        return labels;
    }

    private List<StackPlaneLabel> readStackPlaneLabels() {
        final List<StackPlaneLabel> labels = new ArrayList<>(source.getStackSize());
        for (int plane = 1; plane <= source.getStackSize(); plane++) {
            labels.add(StackPlaneLabel.fromNullable(
                    source.getStack().getSliceLabel(plane)));
        }
        return labels;
    }

    static String hashPixels(final ImageStack stack) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime has no SHA-256 provider", impossible);
        }

        byte[] buffer = null;
        for (int plane = 1; plane <= stack.getSize(); plane++) {
            final Object pixels = stack.getPixels(plane);
            if (pixels instanceof byte[] bytes) {
                digest.update(bytes);
            } else if (pixels instanceof short[] shorts) {
                if (buffer == null) buffer = new byte[HASH_BUFFER_BYTES];
                updateShorts(digest, shorts, buffer);
            } else if (pixels instanceof int[] integers) {
                if (buffer == null) buffer = new byte[HASH_BUFFER_BYTES];
                updateInts(digest, integers, buffer);
            } else if (pixels instanceof float[] floats) {
                if (buffer == null) buffer = new byte[HASH_BUFFER_BYTES];
                updateFloats(digest, floats, buffer);
            } else {
                throw new IllegalArgumentException(
                        "Unsupported ImageJ pixel buffer: " + pixels.getClass().getName());
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void updateShorts(final MessageDigest digest,
            final short[] values, final byte[] buffer) {
        for (int offset = 0; offset < values.length;) {
            final int end = offset + Math.min(values.length - offset, buffer.length / 2);
            int count = 0;
            while (offset < end) {
                final short value = values[offset++];
                buffer[count++] = (byte) (value >>> 8);
                buffer[count++] = (byte) value;
            }
            digest.update(buffer, 0, count);
        }
    }

    private static void updateInts(final MessageDigest digest,
            final int[] values, final byte[] buffer) {
        for (int offset = 0; offset < values.length;) {
            final int end = offset + Math.min(values.length - offset, buffer.length / 4);
            int count = 0;
            while (offset < end) {
                final int value = values[offset++];
                buffer[count++] = (byte) (value >>> 24);
                buffer[count++] = (byte) (value >>> 16);
                buffer[count++] = (byte) (value >>> 8);
                buffer[count++] = (byte) value;
            }
            digest.update(buffer, 0, count);
        }
    }

    private static void updateFloats(final MessageDigest digest,
            final float[] values, final byte[] buffer) {
        for (int offset = 0; offset < values.length;) {
            final int end = offset + Math.min(values.length - offset, buffer.length / 4);
            int count = 0;
            while (offset < end) {
                // Preserve NaN payloads and signed zero in the existing byte order.
                final int value = Float.floatToRawIntBits(values[offset++]);
                buffer[count++] = (byte) (value >>> 24);
                buffer[count++] = (byte) (value >>> 16);
                buffer[count++] = (byte) (value >>> 8);
                buffer[count++] = (byte) value;
            }
            digest.update(buffer, 0, count);
        }
    }

    private static int clamp(final int value, final int lower, final int upper) {
        return Math.max(lower, Math.min(value, upper));
    }
}
