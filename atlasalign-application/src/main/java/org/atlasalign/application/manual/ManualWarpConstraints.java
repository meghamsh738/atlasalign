package org.atlasalign.application.manual;

import java.util.List;
import java.util.Set;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** Persisted reviewer constraints, independent of freely moving grid handles. */
public record ManualWarpConstraints(
        Set<String> anchoredControlIds,
        List<BoundaryAnchor> boundaryAnchors,
        Set<String> releasedBorderControlIds) {
    public ManualWarpConstraints {
        anchoredControlIds = Set.copyOf(anchoredControlIds);
        boundaryAnchors = List.copyOf(boundaryAnchors);
        releasedBorderControlIds = Set.copyOf(releasedBorderControlIds);
        if (anchoredControlIds.stream().anyMatch(String::isBlank)
                || releasedBorderControlIds.stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("Constraint IDs must be nonblank");
        if (!java.util.Collections.disjoint(anchoredControlIds, releasedBorderControlIds))
            throw new IllegalArgumentException("A released border point cannot also be anchored");
        if (boundaryAnchors.size() > 16000)
            throw new IllegalArgumentException("Too many boundary constraints");
    }

    public void validateControls(List<ManualWarpControl> controls) {
        final var ids =
                controls.stream()
                        .map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet());
        final var borderIds =
                controls.stream()
                        .filter(
                                c ->
                                        c.origin()
                                                == ManualWarpControlOrigin
                                                        .ATLAS_TISSUE_BOUNDARY_PAIR)
                        .map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet());
        final var sides =
                controls.stream()
                        .map(ManualWarpControl::atlasSide)
                        .collect(java.util.stream.Collectors.toSet());
        if (ids.size() != controls.size()
                || !ids.containsAll(anchoredControlIds)
                || !borderIds.containsAll(releasedBorderControlIds)
                || boundaryAnchors.stream().anyMatch(a -> !sides.contains(a.side())))
            throw new IllegalArgumentException(
                    "Constraints must belong to active controls and sides");
    }

    public record BoundaryAnchor(
            ManualHemisphereWarp2D.AtlasSide side, Point2D source, Point2D target) {
        public BoundaryAnchor {
            Objects.requireNonNull(side);
            Objects.requireNonNull(source);
            Objects.requireNonNull(target);
        }
    }

    public static ManualWarpConstraints legacy(List<ManualWarpControl> controls) {
        return new ManualWarpConstraints(
                controls.stream()
                        .map(ManualWarpControl::id)
                        .collect(java.util.stream.Collectors.toSet()),
                List.of(),
                Set.of());
    }

    public ManualWarpConstraints withPinned(String id, boolean pinned) {
        var ids = new java.util.HashSet<>(anchoredControlIds);
        if (pinned) ids.add(id);
        else ids.remove(id);
        return new ManualWarpConstraints(ids, boundaryAnchors, releasedBorderControlIds);
    }
}
