package org.atlasalign.plugin.batch;

import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** An unfinished whole-slide crop marker, retained in source-pixel coordinates. */
public record MarkerDraft(String sourceId, Mode mode, List<Point2D> points) {

    public enum Mode {
        RECTANGLE,
        POLYGON
    }

    public MarkerDraft {
        sourceId = requireText(sourceId, "sourceId");
        mode = Objects.requireNonNull(mode, "mode");
        points = List.copyOf(Objects.requireNonNull(points, "points"));
        if (points.isEmpty() || points.size() > 100_000) {
            throw new IllegalArgumentException(
                    "An unfinished marker must contain between 1 and 100000 points");
        }
        if (mode == Mode.RECTANGLE && points.size() != 2) {
            throw new IllegalArgumentException(
                    "An unfinished rectangle must preserve its start and current points");
        }
        points.forEach(point -> Objects.requireNonNull(point, "point"));
    }

    public static MarkerDraft rectangle(
            final String sourceId,
            final Point2D start,
            final Point2D current) {
        return new MarkerDraft(sourceId, Mode.RECTANGLE,
                List.of(Objects.requireNonNull(start, "start"),
                        Objects.requireNonNull(current, "current")));
    }

    public static MarkerDraft polygon(
            final String sourceId,
            final List<Point2D> orderedVertices) {
        return new MarkerDraft(sourceId, Mode.POLYGON, orderedVertices);
    }

    /** Rejects saved coordinates that cannot belong to the identified source. */
    public void validateWithin(final int sourceWidth, final int sourceHeight) {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            throw new IllegalArgumentException(
                    "An unfinished marker needs positive source dimensions");
        }
        for (final Point2D point : points) {
            if (point.x() < 0 || point.x() > sourceWidth
                    || point.y() < 0 || point.y() > sourceHeight) {
                throw new IllegalArgumentException(
                        "An unfinished marker point falls outside its verified source");
            }
        }
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }
}
