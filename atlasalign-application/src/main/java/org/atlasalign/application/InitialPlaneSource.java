package org.atlasalign.application;

/**
 * Auditable source of an initial coronal-level proposal.
 */
public enum InitialPlaneSource {
    LOCAL_DEEPSLICE,
    /** Coronal template match against the original fluorescence preview. */
    HALF_SECTION_ATLAS_MATCH,
    MANUAL_FALLBACK,
    /** The reviewer explicitly chose not to attempt automatic inference. */
    MANUAL_ONLY
}
