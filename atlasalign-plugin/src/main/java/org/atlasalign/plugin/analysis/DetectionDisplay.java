package org.atlasalign.plugin.analysis;

import java.awt.image.BufferedImage;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.export.SourcePixelReader.Bounds;

/** Bounded visible-field render, at native pixel detail when zoomed. Measurement arrays remain read-only. */
final class DetectionDisplay {
    static BufferedImage render(NumericNpy.Array input, NumericNpy.Array ids, NumericNpy.Array probs,
            DetectionService.Record record, int z, Bounds visible, double scale, BooleanSupplier cancelled) {
        final var b = record.bounds();
        final int width = Math.max(1, Math.min(visible.width(), (int) Math.ceil(visible.width() * Math.min(1, scale))));
        final int height = Math.max(1, Math.min(visible.height(), (int) Math.ceil(visible.height() * Math.min(1, scale))));
        final int nc = record.job().selection().channels().size(), pc = probs.shape()[probs.shape().length - 1];
        final var shown = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        // A fixed whole-plane sample keeps display contrast stable while panning.
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        final int stepX = Math.max(1, (int) Math.ceil(b.width() / 512.0));
        final int stepY = Math.max(1, (int) Math.ceil(b.height() / 512.0));
        for (int y = 0; y < b.height(); y += stepY) {
            NumericNpy.check(cancelled);
            for (int x = 0; x < b.width(); x += stepX) {
                double v = input.value(((z * b.height() + y) * b.width() + x) * nc);
                if (Double.isFinite(v)) { min = Math.min(min, v); max = Math.max(max, v); }
            }
        }
        for (int y = 0; y < height; y++) {
            NumericNpy.check(cancelled);
            for (int x = 0; x < width; x++) {
                final int sx = visible.minimumX() - b.minimumX() + x * visible.width() / width;
                final int sy = visible.minimumY() - b.minimumY() + y * visible.height() / height;
                final int i = (z * b.height() + sy) * b.width() + sx;
                final double v = input.value(i * nc);
                int gray = !Double.isFinite(v) || max <= min ? 0 : Math.max(0, Math.min(255, (int) (255 * (v - min) / (max - min))));
                int r = gray, g = gray, blue = gray;
                if (probs.value(i * pc + record.preset().positiveClass() - 1) >= record.preset().probabilityThreshold()) {
                    r = gray / 2; g = Math.min(255, gray / 2 + 105); blue = Math.min(255, gray / 2 + 110);
                }
                if (ids != null && ids.value(i) > 0 && (sx == b.width() - 1 || sy == b.height() - 1
                        || ids.value(i) != ids.value(i + 1) || ids.value(i) != ids.value(i + b.width()))) r = g = blue = 255;
                shown.setRGB(x, y, (r << 16) | (g << 8) | blue);
            }
        }
        return shown;
    }
}
