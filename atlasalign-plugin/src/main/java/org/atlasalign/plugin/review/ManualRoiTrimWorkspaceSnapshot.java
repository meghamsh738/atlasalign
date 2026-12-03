package org.atlasalign.plugin.review;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.core.Point2D;

/** Serializable source-coordinate draft state for the ROI trim tools. */
public record ManualRoiTrimWorkspaceSnapshot(
        ManualRoiTrimMode mode,
        Optional<String> targetRoiId,
        List<Point2D> cutVertices,
        boolean cutReady,
        Optional<Point2D> removeSeed,
        List<String> selectedVertexIds) {

    public ManualRoiTrimWorkspaceSnapshot {
        mode = Objects.requireNonNull(mode, "mode");
        targetRoiId = Objects.requireNonNull(targetRoiId, "targetRoiId");
        targetRoiId = targetRoiId.map(value -> requireText(value,
                "targetRoiId"));
        cutVertices = List.copyOf(Objects.requireNonNull(cutVertices,
                "cutVertices"));
        for (final Point2D point : cutVertices) {
            requireFinite(point);
        }
        removeSeed = Objects.requireNonNull(removeSeed, "removeSeed");
        removeSeed.ifPresent(ManualRoiTrimWorkspaceSnapshot::requireFinite);
        selectedVertexIds = List.copyOf(Objects.requireNonNull(
                selectedVertexIds, "selectedVertexIds"));
        if (selectedVertexIds.stream().anyMatch(value -> value == null
                || value.isBlank())
                || selectedVertexIds.stream().distinct().count()
                        != selectedVertexIds.size()) {
            throw new IllegalArgumentException(
                    "Trim selection vertex identifiers must be nonblank and unique");
        }
        if (mode == ManualRoiTrimMode.NONE
                && (targetRoiId.isPresent() || !cutVertices.isEmpty()
                    || cutReady || removeSeed.isPresent()
                    || !selectedVertexIds.isEmpty())) {
            throw new IllegalArgumentException(
                    "An inactive trim workspace cannot contain a draft");
        }
        if (cutReady && cutVertices.size() < 3) {
            throw new IllegalArgumentException(
                    "A ready cut draft requires at least three vertices");
        }
        if (mode == ManualRoiTrimMode.REMOVE_PIECES
                && (!cutVertices.isEmpty() || cutReady)) {
            throw new IllegalArgumentException(
                    "A piece-removal draft cannot contain cut vertices");
        }
        if (mode != ManualRoiTrimMode.REMOVE_PIECES
                && (removeSeed.isPresent() || !selectedVertexIds.isEmpty())) {
            throw new IllegalArgumentException(
                    "A cut draft cannot contain piece-removal targets");
        }
    }

    public static ManualRoiTrimWorkspaceSnapshot empty() {
        return new ManualRoiTrimWorkspaceSnapshot(ManualRoiTrimMode.NONE,
                Optional.empty(), List.of(), false, Optional.empty(), List.of());
    }

    private static String requireText(final String value,
            final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }

    private static void requireFinite(final Point2D point) {
        Objects.requireNonNull(point, "point");
        if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())) {
            throw new IllegalArgumentException(
                    "Trim workspace coordinates must be finite");
        }
    }
}
