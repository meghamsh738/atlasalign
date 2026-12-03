package org.atlasalign.plugin.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.atlasalign.application.analysis.AnalysisRoi;

/** Source-pixel vertex edits for the independent regional-count outline draft. */
final class RegionalCountOutlineEditor {
    private RegionalCountOutlineEditor() {}

    static List<AnalysisRoi> moveVertex(final List<AnalysisRoi> regions,
            final String regionId, final int sourceSlice, final String partId,
            final String vertexId, final double x, final double y,
            final int sourceWidth, final int sourceHeight) {
        requirePoint(x, y, sourceWidth, sourceHeight);
        return updatePart(regions, regionId, sourceSlice, partId, part ->
                new AnalysisRoi.Part(part.id(), part.operation(), part.vertices().stream()
                        .map(vertex -> vertex.id().equals(vertexId)
                                ? new AnalysisRoi.Vertex(vertex.id(), x, y) : vertex)
                        .toList()));
    }

    static List<AnalysisRoi> insertVertex(final List<AnalysisRoi> regions,
            final String regionId, final int sourceSlice, final String partId,
            final String afterVertexId, final double x, final double y,
            final int sourceWidth, final int sourceHeight) {
        requirePoint(x, y, sourceWidth, sourceHeight);
        final String newId = "vertex-" + UUID.randomUUID();
        return updatePart(regions, regionId, sourceSlice, partId, part -> {
            final List<AnalysisRoi.Vertex> vertices = new ArrayList<>(part.vertices());
            final int after = indexOf(vertices, afterVertexId);
            vertices.add(after + 1, new AnalysisRoi.Vertex(newId, x, y));
            return new AnalysisRoi.Part(part.id(), part.operation(), vertices);
        });
    }

    static List<AnalysisRoi> removeVertex(final List<AnalysisRoi> regions,
            final String regionId, final int sourceSlice, final String partId,
            final String vertexId) {
        return updatePart(regions, regionId, sourceSlice, partId, part -> {
            if (part.vertices().size() <= 3) {
                throw new IllegalArgumentException("A finished outline needs at least three vertices.");
            }
            final List<AnalysisRoi.Vertex> vertices = part.vertices().stream()
                    .filter(vertex -> !vertex.id().equals(vertexId)).toList();
            if (vertices.size() == part.vertices().size()) {
                throw new IllegalArgumentException("Select an outline vertex first.");
            }
            return new AnalysisRoi.Part(part.id(), part.operation(), vertices);
        });
    }

    private static List<AnalysisRoi> updatePart(final List<AnalysisRoi> regions,
            final String regionId, final int sourceSlice, final String partId,
            final java.util.function.UnaryOperator<AnalysisRoi.Part> update) {
        Objects.requireNonNull(regions, "regions");
        if (sourceSlice < 1) throw new IllegalArgumentException("Source slice must be one-based.");
        boolean regionFound = false;
        boolean partFound = false;
        final List<AnalysisRoi> result = new ArrayList<>(regions.size());
        for (final AnalysisRoi region : regions) {
            if (!region.id().equals(regionId)) {
                result.add(region);
                continue;
            }
            regionFound = true;
            final boolean sliceSpecific = region.perSliceOutlines().containsKey(sourceSlice);
            final List<AnalysisRoi.Part> parts = new ArrayList<>(region.perSliceOutlines()
                    .getOrDefault(sourceSlice, region.outline()));
            for (int i = 0; i < parts.size(); i++) {
                if (parts.get(i).id().equals(partId)) {
                    parts.set(i, update.apply(parts.get(i)));
                    partFound = true;
                    break;
                }
            }
            if (!partFound && !sliceSpecific && !region.perSliceOutlines().isEmpty()) {
                throw new IllegalArgumentException("This outline has no editable polygon on the selected source slice.");
            }
            if (!partFound) {
                result.add(region);
                continue;
            }
            if (sliceSpecific) {
                final Map<Integer, List<AnalysisRoi.Part>> overrides =
                        new LinkedHashMap<>(region.perSliceOutlines());
                overrides.put(sourceSlice, List.copyOf(parts));
                result.add(new AnalysisRoi(region.id(), region.name(), region.side(),
                        region.outline(), overrides, region.exclusions(), region.guideDescription()));
            } else {
                result.add(new AnalysisRoi(region.id(), region.name(), region.side(),
                        List.copyOf(parts), region.perSliceOutlines(), region.exclusions(),
                        region.guideDescription()));
            }
        }
        if (!regionFound) throw new IllegalArgumentException("Select a regional outline first.");
        if (!partFound) throw new IllegalArgumentException("Select an outline part first.");
        return List.copyOf(result);
    }

    private static int indexOf(final List<AnalysisRoi.Vertex> vertices,
            final String vertexId) {
        for (int i = 0; i < vertices.size(); i++) {
            if (vertices.get(i).id().equals(vertexId)) return i;
        }
        throw new IllegalArgumentException("Select an outline edge first.");
    }

    private static void requirePoint(final double x, final double y,
            final int sourceWidth, final int sourceHeight) {
        if (sourceWidth <= 0 || sourceHeight <= 0 || !Double.isFinite(x)
                || !Double.isFinite(y) || x < 0 || y < 0
                || x > sourceWidth - 1 || y > sourceHeight - 1) {
            throw new IllegalArgumentException("Outline vertices must stay inside the original source image.");
        }
    }
}
