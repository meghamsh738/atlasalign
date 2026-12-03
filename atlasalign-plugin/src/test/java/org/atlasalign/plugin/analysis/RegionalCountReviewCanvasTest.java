package org.atlasalign.plugin.analysis;

import java.util.concurrent.atomic.AtomicInteger;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.SourceImageSnapshot;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RegionalCountReviewCanvasTest {
    @Test void samplesExactNativePixelsAcrossStripBoundaries() {
        var reads = new AtomicInteger();
        var reader = new SourcePixelReader() {
            public SourceImageSnapshot snapshot() { throw new AssertionError("The caller verifies the source"); }
            public PixelBlock readPlane(int c, int z, int t, Bounds b) {
                assertArrayEquals(new int[]{2, 3, 1}, new int[]{c, z, t});
                reads.incrementAndGet();
                byte[] data = new byte[b.pixelCount()];
                for (int y = 0; y < b.height(); y++)
                    for (int x = 0; x < b.width(); x++)
                        data[y * b.width() + x] = (byte) intensity(x + b.minimumX(), y + b.minimumY());
                return new ByteBlock(b.width(), b.height(), data);
            }
        };
        var crop = new Bounds(142, 87, 1536, 1052);
        int width = 43, height = 99;
        var shown = RegionalCountReviewCanvas.renderVisible(reader, 2, 3, 1, crop, width, height, () -> false);
        int[] raw = new int[width * height];
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++)
                raw[y * width + x] = intensity(142 + x * 1536 / width, 87 + y * 1052 / height);
        int min = java.util.Arrays.stream(raw).min().orElseThrow();
        int max = java.util.Arrays.stream(raw).max().orElseThrow();
        for (int i = 0; i < raw.length; i++) {
            int expected = (int) Math.round(255.0 * (raw[i] - min) / (max - min));
            assertEquals(expected, shown.getRGB(i % width, i / width) & 255);
        }
        assertEquals(2, reads.get());
    }

    private static int intensity(int x, int y) { return (13 * x + 31 * y) & 255; }
}
