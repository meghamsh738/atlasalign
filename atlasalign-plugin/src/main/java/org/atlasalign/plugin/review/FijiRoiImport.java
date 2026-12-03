package org.atlasalign.plugin.review;

import ij.gui.PolygonRoi;
import ij.gui.Roi;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import org.atlasalign.application.roi.ManualRoiFootprint;
import org.atlasalign.application.roi.ReviewerRoi;
import org.atlasalign.application.roi.ReviewerRoiPart;
import org.atlasalign.application.roi.ReviewerRoiSession.CompletedImport;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.ReviewerRoiVertex;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;

/** Explicit, all-or-nothing source-coordinate conversion; never clamps or smooths. */
final class FijiRoiImport {
    private FijiRoiImport() { }

    /** ImageJ getSelectedRoisAsArray falls back to all; use explicit indices instead. */
    static Roi[] selectedOnly(final Roi[] all, final int[] selectedIndices) {
        final Roi[] selected = new Roi[selectedIndices.length];
        for (int index = 0; index < selectedIndices.length; index++) {
            final int sourceIndex = selectedIndices[index];
            if (sourceIndex < 0 || sourceIndex >= all.length) {
                throw new IllegalArgumentException("The ROI Manager selection changed; choose the ROIs again");
            }
            selected[index] = all[sourceIndex];
        }
        return selected;
    }

    static List<CompletedImport> prepare(final Roi[] rois,
            final int width, final int height, final ReviewerRoiSide side,
            final BooleanSupplier cancelled, final IntConsumer progress) {
        if (rois.length == 0) throw new IllegalArgumentException("No ROIs were chosen");
        final List<CompletedImport> prepared = new ArrayList<>();
        for (int index = 0; index < rois.length; index++) {
            checkCancelled(cancelled);
            final Roi source = rois[index];
            final String name = source.getName() == null || source.getName().isBlank()
                    ? "Imported ROI " + (index + 1) : source.getName();
            try {
                final List<Point2D> points = points(source);
                final List<ReviewerRoiVertex> vertices = new ArrayList<>();
                for (int i = 0; i < points.size(); i++) {
                    final Point2D point = points.get(i);
                    if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())
                            || point.x() < 0 || point.y() < 0
                            || point.x() > width - 1.0 || point.y() > height - 1.0) {
                        throw new IllegalArgumentException("points extend outside this image's editable pixel-centre bounds; check the source image. Nothing is clipped");
                    }
                    vertices.add(new ReviewerRoiVertex("import-vertex-" + i, point));
                }
                final ReviewerRoiPart part = new ReviewerRoiPart("import-part",
                        RoiPartOperation.ADD, vertices, true);
                final ReviewerRoi candidate = new ReviewerRoi("import", name, side,
                        Optional.empty(), List.of(part), true, true);
                final ManualRoiFootprint footprint = ManualRoiFootprint.rasterize(
                        candidate, width, height);
                final var nativeBounds = source.getBounds();
                final var bounds = footprint.bounds();
                final int firstX = Math.max(0, Math.min(nativeBounds.x, bounds.minimumX()));
                final int firstY = Math.max(0, Math.min(nativeBounds.y, bounds.minimumY()));
                final int lastX = Math.min(width, Math.max(nativeBounds.x + nativeBounds.width,
                        bounds.maximumXExclusive()));
                final int lastY = Math.min(height, Math.max(nativeBounds.y + nativeBounds.height,
                        bounds.maximumYExclusive()));
                for (int y = firstY; y < lastY; y++) {
                    checkCancelled(cancelled);
                    for (int x = firstX; x < lastX; x++) {
                        if (source.contains(x, y) != footprint.containsSourcePixel(x, y)) {
                            throw new IllegalArgumentException("this boundary cannot be represented as an editable polygon with the identical Fiji mask. Keep it in ROI Manager or draw a new outline; no approximation was imported");
                        }
                    }
                }
                prepared.add(new CompletedImport(name, side, List.of(part)));
                progress.accept((index + 1) * 100 / rois.length);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("'" + name + "': " + invalid.getMessage()
                        + ". No ROIs were imported.", invalid);
            }
        }
        return List.copyOf(prepared);
    }

    private static List<Point2D> points(final Roi roi) {
        final List<Point2D> result = new ArrayList<>();
        if (roi.getType() == Roi.RECTANGLE && roi.getCornerDiameter() == 0) {
            final var r = roi.getFloatBounds();
            // ImageJ area coordinates describe cell edges; AtlasAlign stores pixel centres.
            result.add(new Point2D(r.x - .5, r.y - .5));
            result.add(new Point2D(r.x + r.width - .5, r.y - .5));
            result.add(new Point2D(r.x + r.width - .5, r.y + r.height - .5));
            result.add(new Point2D(r.x - .5, r.y + r.height - .5));
        } else if (roi instanceof PolygonRoi polygon && !polygon.isSplineFit()
                && (roi.getType() == Roi.POLYGON || roi.getType() == Roi.FREEROI
                    || roi.getType() == Roi.TRACED_ROI)) {
            final var p = polygon.getFloatPolygon();
            for (int i = 0; i < p.npoints; i++) {
                result.add(new Point2D(p.xpoints[i] - .5, p.ypoints[i] - .5));
            }
        } else {
            throw new IllegalArgumentException("only unsmoothed area polygons and plain rectangles are supported; compound shapes, holes, curves, lines and points are not flattened");
        }
        if (result.size() < 3) throw new IllegalArgumentException("an area needs at least three points");
        return result;
    }

    private static void checkCancelled(final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException("ROI import cancelled; existing ROIs are unchanged");
    }
}
