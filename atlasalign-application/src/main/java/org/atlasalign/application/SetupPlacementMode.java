package org.atlasalign.application;

/** Persisted with review content so placement automation follows Undo/Redo. */
public enum SetupPlacementMode {
    /** Exact legacy placement, with its historical editing policy. */
    PRESERVED,
    /** Fit new plane/outline inputs until the reviewer positions the atlas. */
    AUTOMATIC,
    /** Affine placement remains editable, but automatic refitting is suspended. */
    MANUAL;

    public boolean flexibleAffine() { return this != PRESERVED; }
}
