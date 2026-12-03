package org.atlasalign.application.manual;

/** Recorded validation contract; legacy solved meshes keep their original contract. */
public enum ManualWarpValidationPolicy {
    LEGACY_BOUNDED,
    FLEXIBLE_NONFOLDING;

    boolean bounded() {
        return this == LEGACY_BOUNDED;
    }
}
