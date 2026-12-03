package org.atlasalign.application.manual;

import java.util.Objects;
import java.util.Optional;
import org.atlasalign.core.Point2D;

/** Exact display-only correspondence; never fits or audits another mesh. */
public record BoundaryWarpPreviewMapping(
        Optional<ManualHemisphereWarp2D> installed,
        ManualHemisphereWarp2D proposed) {
    public BoundaryWarpPreviewMapping {
        installed = Objects.requireNonNull(installed, "installed");
        proposed = Objects.requireNonNull(proposed, "proposed");
    }

    public Point2D apply(final ManualHemisphereWarp2D.AtlasSide side,
            final Point2D installedPoint) {
        final Point2D source = installed.map(warp -> warp.inverse(side, installedPoint))
                .orElse(installedPoint);
        return proposed.apply(side, source);
    }
}
