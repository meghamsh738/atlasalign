package org.atlasalign.application.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.application.roi.ManualRoiFootprint;
import org.atlasalign.application.roi.ReviewerRoi;
import org.atlasalign.application.roi.ReviewerRoiPart;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.ReviewerRoiVertex;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;

/** Captured independent analysis geometry. Never writes back to the alignment ROI. */
public record AnalysisRoi(String id, String name, ReviewerRoiSide side,
        List<Part> outline, Map<Integer, List<Part>> perSliceOutlines,
        List<Part> exclusions, String guideDescription) {
    public record Vertex(String id, double x, double y) {
        public Vertex {
            Objects.requireNonNull(id, "id");
            if (!Double.isFinite(x) || !Double.isFinite(y)) throw new IllegalArgumentException("ROI coordinates must be finite");
        }
    }
    public record Part(String id, RoiPartOperation operation, List<Vertex> vertices) {
        public Part {
            Objects.requireNonNull(id, "id"); Objects.requireNonNull(operation, "operation");
            vertices = List.copyOf(vertices);
            if (vertices.size() < 3) throw new IllegalArgumentException("Analysis outlines must be finished polygons");
        }
    }
    public AnalysisRoi {
        if (Objects.requireNonNull(id, "id").isBlank() || Objects.requireNonNull(name, "name").isBlank())
            throw new IllegalArgumentException("Analysis regions need an ID and name");
        Objects.requireNonNull(side, "side");
        outline = List.copyOf(outline); exclusions = List.copyOf(exclusions);
        final var overrides = new java.util.LinkedHashMap<Integer, List<Part>>();
        perSliceOutlines.forEach((z, parts) -> {
            if (z < 1) throw new IllegalArgumentException("Per-plane outlines use one-based source Z indices");
            overrides.put(z, List.copyOf(parts));
        });
        perSliceOutlines = Map.copyOf(overrides);
        guideDescription = Objects.requireNonNullElse(guideDescription, "Independent outline");
    }
    public static AnalysisRoi capture(final ReviewerRoi roi) {
        if (!roi.finished()) throw new IllegalArgumentException("Finish the ROI before analysis: " + roi.name());
        return new AnalysisRoi(roi.id(), roi.name(), roi.side(), parts(roi.parts()), Map.of(), List.of(),
                roi.guideLink().map(Object::toString).orElse("Independent outline; anatomy not automatically reviewed"));
    }
    private static List<Part> parts(final List<ReviewerRoiPart> parts) {
        return parts.stream().map(p -> new Part(p.id(), p.operation(), p.vertices().stream()
                .map(v -> new Vertex(v.id(), v.sourcePoint().x(), v.sourcePoint().y())).toList())).toList();
    }
    private ReviewerRoi atSlice(final int slice) {
        final List<ReviewerRoiPart> parts = new ArrayList<>();
        for (final Part part : perSliceOutlines.getOrDefault(slice, outline)) parts.add(toPart(part, part.operation(), "outline:"));
        for (final Part exclusion : exclusions) parts.add(toPart(exclusion, RoiPartOperation.SUBTRACT, "exclusion:"));
        return new ReviewerRoi(id, name, side, Optional.empty(), parts, true, true);
    }
    private static ReviewerRoiPart toPart(final Part part, final RoiPartOperation operation, final String prefix) {
        return new ReviewerRoiPart(prefix + part.id(), operation, part.vertices().stream()
                .map(v -> new ReviewerRoiVertex(v.id(), new Point2D(v.x(), v.y()))).toList(), true);
    }
    /** Common cropped XY bounds allow exact exchange of differing per-plane masks. */
    public RegionalMeasurements.Region rasterize(final int width, final int height,
            final AnalysisSelection selection, final Bounds bounds, final BooleanSupplier cancelled) {
        for (final int slice : perSliceOutlines.keySet()) {
            if (slice < selection.firstSlice() || slice > selection.lastSlice())
                throw new IllegalArgumentException("Per-plane refinement is outside the selected Z range");
        }
        final List<BitSet> masks = new ArrayList<>();
        final Map<ReviewerRoi, BitSet> cache = new java.util.HashMap<>();
        for (int z = selection.firstSlice(); z <= selection.lastSlice(); z++) {
            final ReviewerRoi roi = atSlice(z);
            if (!roi.finished()) throw new IllegalArgumentException("An analysis plane has no finished ADD outline");
            if (cache.containsKey(roi)) { masks.add(cache.get(roi)); continue; }
            final BitSet mask = ManualRoiFootprint.rasterizeWindow(roi, width, height, bounds, cancelled);
            cache.put(roi, mask);
            masks.add(mask);
        }
        return new RegionalMeasurements.Region(id, name, side.name(), bounds, selection.firstSlice(), masks);
    }
}
