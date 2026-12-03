package org.atlasalign.plugin.analysis;

import java.awt.Rectangle;
import org.atlasalign.application.export.SourcePixelReader.Bounds;

/** Display-only mapping. Source coordinates name pixel centres, including crop offsets. */
final class AnalysisViewport {
    private Bounds bounds = new Bounds(0, 0, 1, 1);
    private int width = 1, height = 1;
    private double zoom = 1, panX, panY;

    void bounds(Bounds next) { bounds = next; fit(); }
    void size(int w, int h) { width = Math.max(25, w); height = Math.max(36, h); clampPan(); }
    void fit() { zoom = 1; panX = panY = 0; }
    Rectangle area() { return new Rectangle(12, 25, Math.max(1, width - 24), Math.max(1, height - 35)); }
    double scale() { return Math.max(.0001, Math.min((width - 24.0) / bounds.width(), (height - 35.0) / bounds.height())) * zoom; }
    private double originX() { return 12 + (width - 24 - bounds.width() * scale()) / 2; }
    private double originY() { return 25 + (height - 35 - bounds.height() * scale()) / 2; }
    double screenX(double x) { return originX() + panX + (x - bounds.minimumX() + .5) * scale(); }
    double screenY(double y) { return originY() + panY + (y - bounds.minimumY() + .5) * scale(); }
    double sourceX(double x) { return bounds.minimumX() + (x - originX() - panX) / scale() - .5; }
    double sourceY(double y) { return bounds.minimumY() + (y - originY() - panY) / scale() - .5; }
    void zoom(double factor, double x, double y) {
        if (!Double.isFinite(factor) || factor <= 0) return;
        if (!contains(x, y)) {
            // Toolbar zoom and wheel events in empty margins target visible image content.
            x = (Math.max(12, originX() + panX) + Math.min(width - 12, originX() + panX + bounds.width() * scale())) / 2;
            y = (Math.max(25, originY() + panY) + Math.min(height - 10, originY() + panY + bounds.height() * scale())) / 2;
        }
        final double sx = sourceX(x), sy = sourceY(y);
        zoom = Math.max(.25, Math.min(64, zoom * factor));
        panX = x - originX() - (sx - bounds.minimumX() + .5) * scale();
        panY = y - originY() - (sy - bounds.minimumY() + .5) * scale();
        clampPan();
    }
    void pan(double dx, double dy) {
        panX += dx; panY += dy; clampPan();
    }
    private void clampPan() {
        final double iw = bounds.width() * scale(), ih = bounds.height() * scale();
        final double visibleX = Math.min(area().width, Math.min(32, iw));
        final double visibleY = Math.min(area().height, Math.min(32, ih));
        final double centeredX = (area().width - iw) / 2, centeredY = (area().height - ih) / 2;
        panX = Math.max(visibleX - iw - centeredX, Math.min(area().width - visibleX - centeredX, panX));
        panY = Math.max(visibleY - ih - centeredY, Math.min(area().height - visibleY - centeredY, panY));
    }
    boolean contains(double x, double y) {
        if (!area().contains(x, y)) return false;
        final double sx = sourceX(x), sy = sourceY(y);
        return sx >= bounds.minimumX() - .5 && sx < bounds.maximumXExclusive() - .5
                && sy >= bounds.minimumY() - .5 && sy < bounds.maximumYExclusive() - .5;
    }
    Bounds visible() {
        final Rectangle a = area();
        final int x = Math.max(bounds.minimumX(), Math.min(bounds.maximumXExclusive() - 1, (int) Math.floor(sourceX(a.x) + .5)));
        final int y = Math.max(bounds.minimumY(), Math.min(bounds.maximumYExclusive() - 1, (int) Math.floor(sourceY(a.y) + .5)));
        final int endX = Math.max(x + 1, Math.min(bounds.maximumXExclusive(), (int) Math.ceil(sourceX(a.getMaxX()) + .5)));
        final int endY = Math.max(y + 1, Math.min(bounds.maximumYExclusive(), (int) Math.ceil(sourceY(a.getMaxY()) + .5)));
        return new Bounds(x, y, endX - x, endY - y);
    }
}
