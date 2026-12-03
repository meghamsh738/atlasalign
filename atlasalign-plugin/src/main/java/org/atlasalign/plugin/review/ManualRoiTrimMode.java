package org.atlasalign.plugin.review;

/** The active, source-coordinate tool for a reviewer ROI trim draft. */
public enum ManualRoiTrimMode {
    NONE,
    REMOVE_PIECES,
    CUT_RECTANGLE,
    CUT_POLYGON,
    CUT_FREEHAND
}
