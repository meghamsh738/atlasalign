package org.atlasalign.application.manual;

/** Provenance of one reviewer-editable coarse boundary correspondence. */
public enum BoundaryFitMatchOrigin {
    AUTO_SUGGESTED,
    USER_PLACED,
    /** An explicit reset uses the current atlas arc as its baseline. */
    CURRENT_BORDER,
    /** Hidden draft tombstone retains the released neighboring intervals. */
    DELETED
}
