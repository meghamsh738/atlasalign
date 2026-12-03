package org.atlasalign.application;

import org.atlasalign.core.Point2D;

/** A coarse screen location for guiding inspection of a measured preview point. */
public final class PreviewImageArea {
    private PreviewImageArea() {}

    public static String describe(Point2D point, int width, int height) {
        if (point.x() < -0.5 || point.x() > width - 0.5 || point.y() < -0.5 || point.y() > height - 0.5)
            return "outside the image";
        final String row = point.y() < height / 3.0 ? "upper" : point.y() > 2.0 * height / 3 ? "lower" : "middle";
        final String column = point.x() < width / 3.0 ? "left" : point.x() > 2.0 * width / 3 ? "right" : "centre";
        return row.equals("middle") && column.equals("centre") ? "at the centre of the image"
                : "at the " + row + " " + column + " of the image";
    }
}
