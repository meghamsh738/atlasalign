package org.atlasalign.plugin.analysis;

import java.awt.image.BufferedImage;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.export.SourcePixelReader;

/** Bounded display sampling only. Never resizes the source or measurement geometry. */
public final class AnalysisPreview {
    private AnalysisPreview() { }
    public static BufferedImage read(SourcePixelReader source, AnalysisJob job, BooleanSupplier cancelled) {
        final int sw = job.source().metadata().width(), sh = job.source().metadata().height();
        final double ratio = Math.min(1, 1200.0 / Math.max(sw, sh));
        final int width = Math.max(1, (int) Math.ceil(sw * ratio)), height = Math.max(1, (int) Math.ceil(sh * ratio));
        final double[] pixels = new double[width * height]; double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int y = 0; y < height; y++) {
            NumericNpy.check(cancelled); final int sy = Math.min(sh - 1, (int) (y / ratio));
            final var block = source.readPlane(job.selection().channels().get(0).sourceChannel(), job.selection().firstSlice(),
                    job.selection().frame(), new SourcePixelReader.Bounds(0, sy, sw, 1));
            final Object data = block instanceof SourcePixelReader.ByteBlock b ? b.pixels()
                    : block instanceof SourcePixelReader.UnsignedShortBlock b ? b.pixels() : ((SourcePixelReader.FloatBlock) block).pixels();
            for (int x = 0; x < width; x++) {
                int sx = Math.min(sw - 1, (int) (x / ratio));
                double v = data instanceof byte[] b ? b[sx] & 255 : data instanceof short[] b ? b[sx] & 65535 : ((float[]) data)[sx];
                pixels[y * width + x] = v;
                if (Double.isFinite(v)) { min = Math.min(min, v); max = Math.max(max, v); }
            }
        }
        final var image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        for (int i = 0; i < pixels.length; i++) {
            int v = !Double.isFinite(pixels[i]) || max <= min ? 0 : Math.max(0, Math.min(255, (int) (255 * (pixels[i] - min) / (max - min))));
            image.getRaster().setSample(i % width, i / width, 0, v);
        }
        return image;
    }
}
