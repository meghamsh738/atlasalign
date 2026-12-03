package org.atlasalign.application;

/**
 * Performance provenance for a baseline mask-registration proposal.
 */
public enum RegistrationObjectiveMode {
    EXACT_FULL_RESOLUTION_COMPLETE_BOUNDARY,
    EXACT_FULL_RESOLUTION_EXTERIOR_BOUNDARY,
    FULL_SECTION_EXTENT_DICE,
    PROVISIONAL_TISSUE_OUTLINE,
    /** A photographed half aligned at the supplied atlas level for manual review. */
    PROVISIONAL_HALF_OUTLINE,
    HALF_SECTION_ATLAS_MATCH,
    /** A reviewer-controlled centered start; no tissue fit was performed. */
    MANUAL_REGION_PLACEMENT
}
