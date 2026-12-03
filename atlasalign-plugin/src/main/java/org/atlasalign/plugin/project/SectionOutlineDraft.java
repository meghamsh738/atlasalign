package org.atlasalign.plugin.project;

import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** Uncommitted outline strokes, in the project's fixed preview coordinates. */
public record SectionOutlineDraft(List<Point2D> points, List<Integer> strokeStarts,
        boolean freehand, boolean drawing) {
    public static final int MAXIMUM_POINTS = 4096;

    public SectionOutlineDraft {
        points = List.copyOf(Objects.requireNonNull(points, "points"));
        strokeStarts = List.copyOf(Objects.requireNonNull(strokeStarts, "strokeStarts"));
        if (points.size() > MAXIMUM_POINTS || !drawing && !points.isEmpty())
            throw new IllegalArgumentException("Invalid section-outline draft");
        int previous = -1;
        for (int start : strokeStarts) {
            if (start <= previous || start < 0 || start >= points.size())
                throw new IllegalArgumentException("Invalid outline stroke boundary");
            previous = start;
        }
        if (!points.isEmpty() && (strokeStarts.isEmpty() || strokeStarts.get(0) != 0))
            throw new IllegalArgumentException("Outline draft must start with its first stroke");
    }

    public static SectionOutlineDraft empty() {
        return new SectionOutlineDraft(List.of(), List.of(), false, false);
    }
}
