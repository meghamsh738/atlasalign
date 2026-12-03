package org.atlasalign.io.imagej;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.LUT;
import ij.process.ColorProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.atlasalign.application.RegistrationPreview;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.core.StackPlaneLabel;
import org.junit.jupiter.api.Test;

class ImagePlusSourceImageTest {

    @Test
    void regionSnapshotsMatchIndependentExactCztCropsWithoutSourceWrites() {
        for (int width : new int[] {13, 65541}) {
            final int height = 4, cropX = 2, cropY = 1, cropWidth = width - 4, cropHeight = 2;
            for (Class<?> type : List.of(byte.class, short.class, int.class, float.class)) {
                final var stack = new ImageStack(width,height);
                final var cropped = new ImageStack(cropWidth,cropHeight);
                for (int plane=0; plane<4; plane++) {
                    final Object full = java.lang.reflect.Array.newInstance(type,width*height);
                    for (int i=0;i<width*height;i++) {
                        if(full instanceof byte[] values) values[i]=(byte)(i*31+plane);
                        else if(full instanceof short[] values) values[i]=(short)(i*257+plane);
                        else if(full instanceof int[] values) values[i]=i*65537+plane;
                        else ((float[])full)[i]=Float.intBitsToFloat(i%6==0?0x7fc00001:i%6==1?0x80000000:i*257+plane);
                    }
                    final Object cut=java.lang.reflect.Array.newInstance(type,cropWidth*cropHeight);
                    for(int row=0;row<cropHeight;row++) System.arraycopy(full,(cropY+row)*width+cropX,cut,row*cropWidth,cropWidth);
                    stack.addSlice("plane "+plane,full);cropped.addSlice("plane "+plane,cut);
                }
                final var image=new ImagePlus("source",stack);image.setDimensions(2,2,1);
                final var crop=new ImagePlus("crop",cropped);crop.setDimensions(2,2,1);
                final var calibration=new Calibration();calibration.pixelWidth=.43;calibration.pixelHeight=.71;calibration.setUnit("um");
                image.setCalibration(calibration);crop.setCalibration(calibration.copy());
                var adapter=new ImagePlusSourceImage(image);var original=adapter.snapshot();
                assertEquals(new ImagePlusSourceImage(crop).snapshot(),adapter.snapshotRegion(cropX,cropY,cropWidth,cropHeight),type.getName());
                assertEquals(original,adapter.snapshot());
                assertEquals(original,adapter.snapshotRegion(0,0,width,height));
                assertThrows(IllegalArgumentException.class,()->adapter.snapshotRegion(-1,0,1,1));
                assertThrows(IllegalArgumentException.class,()->adapter.snapshotRegion(width,0,1,1));
                assertThrows(IllegalArgumentException.class,()->adapter.snapshotRegion(0,0,0,1));
            }
        }
    }

    @Test
    void chunkedHashesMatchCanonicalBytesAcrossBufferAndPlaneBoundaries() throws Exception {
        for (int length : new int[] {1, 16383, 16384, 16385, 32767, 32768, 32769, 65539}) {
            byte[] bytes = new byte[length];
            short[] shorts = new short[length];
            int[] ints = new int[length];
            float[] floats = new float[length];
            int[] special = {0, 0x80000000, 0x7fc00001, 0xffc00002, 0x7f800000, 0xff800000};
            for (int i = 0; i < length; i++) {
                bytes[i] = (byte) (i * 31);
                shorts[i] = (short) (i * 257);
                ints[i] = i * 65537 ^ 0x80000000;
                floats[i] = Float.intBitsToFloat(i < special.length ? special[i] : i * 257);
            }
            for (Object pixels : new Object[] {bytes, shorts, ints, floats}) {
                var stack = new ImageStack(length, 1);
                stack.addSlice("first", pixels);
                stack.addSlice("second", pixels);
                var canonical = ByteBuffer.allocate(length * 4).order(ByteOrder.BIG_ENDIAN);
                for (int i = 0; i < length; i++) {
                    if (pixels instanceof byte[] values) canonical.put(values[i]);
                    else if (pixels instanceof short[] values) canonical.putShort(values[i]);
                    else if (pixels instanceof int[] values) canonical.putInt(values[i]);
                    else canonical.putInt(Float.floatToRawIntBits(((float[]) pixels)[i]));
                }
                var digest = MessageDigest.getInstance("SHA-256");
                digest.update(canonical.array(), 0, canonical.position());
                digest.update(canonical.array(), 0, canonical.position());
                assertEquals(HexFormat.of().formatHex(digest.digest()), ImagePlusSourceImage.hashPixels(stack),
                        pixels.getClass().getName() + " length " + length);
            }
        }
    }

    @Test
    void floatHashRetainsNanPayloadsAndSignedZero() {
        for (int[] bits : new int[][] {{0x7fc00001, 0x7fc00002}, {0, 0x80000000}}) {
            var first = new ImageStack(1, 1);
            first.addSlice(null, new float[] {Float.intBitsToFloat(bits[0])});
            var second = new ImageStack(1, 1);
            second.addSlice(null, new float[] {Float.intBitsToFloat(bits[1])});
            org.junit.jupiter.api.Assertions.assertNotEquals(
                    ImagePlusSourceImage.hashPixels(first), ImagePlusSourceImage.hashPixels(second));
            assertEquals(bits[0], Float.floatToRawIntBits(((float[]) first.getPixels(1))[0]));
            assertEquals(bits[1], Float.floatToRawIntBits(((float[]) second.getPixels(1))[0]));
        }
    }

    @Test
    void explicitOpticalPlaneIgnoresActiveFijiPositionWithoutChangingIt() {
        final ImageStack stack = new ImageStack(8, 8);
        for (int t = 1; t <= 2; t++) for (int z = 1; z <= 3; z++) for (int c = 1; c <= 2; c++) {
            final short[] values = new short[64];
            java.util.Arrays.fill(values, (short) (100 * t + 10 * z + c));
            stack.addSlice("C" + c + " Z" + z + " T" + t, values);
        }
        final ImagePlus image = new ImagePlus("hyperstack", stack);
        image.setDimensions(2, 3, 2);
        image.setPosition(2, 3, 2);
        final var source = new ImagePlusSourceImage(image);
        final var before = source.snapshot();
        final var input = new org.atlasalign.application.RegistrationInput(1, 2, 1);
        final var result = new org.atlasalign.application.SafeImageIntakeService()
                .preparePreview(source, input, 64);
        assertEquals(input, org.atlasalign.application.RegistrationInput.from(result.preview()));
        for (float pixel : result.preview().pixels()) assertEquals(121f, pixel);
        assertEquals(2, image.getC());
        assertEquals(3, image.getZ());
        assertEquals(2, image.getT());
        assertEquals(before, source.snapshot());
        assertThrows(IllegalArgumentException.class, () -> source.createPreview(
                new org.atlasalign.application.RegistrationInput(1, 4, 1), 64));
    }

    @Test
    void previewLeavesPixelsDimensionsChannelsAndCalibrationUnchanged() {
        final ImagePlus image = twoChannelImage();
        final ImagePlusSourceImage source = new ImagePlusSourceImage(image);
        final short[] channelOneBefore =
                ((short[]) image.getStack().getPixels(1)).clone();
        final short[] channelTwoBefore =
                ((short[]) image.getStack().getPixels(2)).clone();
        final SourceImageSnapshot before = source.snapshot();

        final RegistrationPreview preview = source.createPreview(2, 64);
        final SourceImageSnapshot after = source.snapshot();

        assertEquals(before, after);
        assertArrayEquals(channelOneBefore, (short[]) image.getStack().getPixels(1));
        assertArrayEquals(channelTwoBefore, (short[]) image.getStack().getPixels(2));
        assertNotSame(image.getStack().getPixels(2), preview.pixels());
        assertEquals(List.of("DAPI", "GFP"), after.metadata().channelLabels());
        assertEquals(
                List.of(
                        StackPlaneLabel.fromNullable("DAPI"),
                        StackPlaneLabel.fromNullable("GFP")),
                after.metadata().stackPlaneLabels());
        assertEquals(0.65, after.metadata().calibration().pixelWidth());
        assertEquals("µm", after.metadata().calibration().spatialUnit());
        assertEquals(2, preview.channel());
    }

    @Test
    void previewSamplesTheSelectedChannelAndIsBounded() {
        final ImagePlusSourceImage source = new ImagePlusSourceImage(twoChannelImage());

        final RegistrationPreview preview = source.createPreview(2, 64);

        assertEquals(64, preview.mapping().previewWidth());
        assertEquals(32, preview.mapping().previewHeight());
        assertEquals(1_129f, preview.pixels()[0]);
        assertEquals(1_255f, preview.pixels()[preview.pixels().length - 1]);
    }

    @Test
    void previewLeavesActivePositionDisplayRangeAndLookupTableUnchanged() {
        final CompositeImage image =
                new CompositeImage(twoChannelImage(), CompositeImage.COMPOSITE);
        image.setPosition(2, 1, 1);
        image.setDisplayRange(900, 1_300);
        final int channelBefore = image.getC();
        final int sliceBefore = image.getZ();
        final int frameBefore = image.getT();
        final double minimumBefore = image.getDisplayRangeMin();
        final double maximumBefore = image.getDisplayRangeMax();
        final LUT lutBefore = image.getChannelLut();

        new ImagePlusSourceImage(image).createPreview(1, 64);

        assertEquals(channelBefore, image.getC());
        assertEquals(sliceBefore, image.getZ());
        assertEquals(frameBefore, image.getT());
        assertEquals(minimumBefore, image.getDisplayRangeMin());
        assertEquals(maximumBefore, image.getDisplayRangeMax());
        assertArrayEquals(lutBefore.getBytes(), image.getChannelLut().getBytes());
    }

    @Test
    void snapshotDistinguishesNullBlankAndGeneratedLookingLabelsAcrossPlanes() {
        final ImagePlus image = twoChannelImage();
        image.getStack().setSliceLabel(null, 1);
        image.getStack().setSliceLabel("", 2);
        final ImagePlusSourceImage source = new ImagePlusSourceImage(image);
        final SourceImageSnapshot before = source.snapshot();

        image.getStack().setSliceLabel("Channel 1", 1);
        final SourceImageSnapshot after = source.snapshot();

        assertEquals(StackPlaneLabel.fromNullable(null),
                before.metadata().stackPlaneLabels().get(0));
        assertEquals(StackPlaneLabel.fromNullable(""),
                before.metadata().stackPlaneLabels().get(1));
        org.junit.jupiter.api.Assertions.assertNotEquals(before, after);
    }

    @Test
    void hyperstackPreviewUsesRequestedChannelAtCurrentZAndT() {
        final int width = 8;
        final int height = 8;
        final ImageStack stack = new ImageStack(width, height);
        for (int plane = 1; plane <= 8; plane++) {
            final short[] pixels = new short[width * height];
            java.util.Arrays.fill(pixels, (short) plane);
            stack.addSlice("plane-" + plane, pixels);
        }
        final ImagePlus image = new ImagePlus("C2-Z2-T2", stack);
        image.setDimensions(2, 2, 2);
        image.setOpenAsHyperStack(true);
        image.setPosition(2, 2, 2);

        final RegistrationPreview preview =
                new ImagePlusSourceImage(image).createPreview(1, 64);

        assertEquals(7f, preview.pixels()[0]);
        assertEquals(1, preview.channel());
        assertEquals(2, preview.sourceSlice());
        assertEquals(2, preview.sourceFrame());
        assertEquals(2, image.getC());
        assertEquals(2, image.getZ());
        assertEquals(2, image.getT());
    }

    @Test
    void packedRgbRequiresExplicitChannelSplitting() {
        final ImagePlus rgb =
                new ImagePlus("rgb", new ColorProcessor(8, 8));

        assertThrows(IllegalArgumentException.class,
                () -> new ImagePlusSourceImage(rgb).createPreview(1, 64));
    }

    private static ImagePlus twoChannelImage() {
        final int width = 128;
        final int height = 64;
        final ImageStack stack = new ImageStack(width, height);
        final short[] dapi = new short[width * height];
        final short[] gfp = new short[width * height];
        for (int i = 0; i < dapi.length; i++) {
            dapi[i] = (short) i;
            gfp[i] = (short) (1_000 + (i % 256));
        }
        stack.addSlice("DAPI", dapi);
        stack.addSlice("GFP", gfp);
        final ImagePlus image = new ImagePlus("source", stack);
        image.setDimensions(2, 1, 1);
        image.setOpenAsHyperStack(true);
        final Calibration calibration = new Calibration();
        calibration.pixelWidth = 0.65;
        calibration.pixelHeight = 0.65;
        calibration.setUnit("um");
        image.setCalibration(calibration);
        return image;
    }
}
