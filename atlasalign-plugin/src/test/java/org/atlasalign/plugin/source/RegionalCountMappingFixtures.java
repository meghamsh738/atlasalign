package org.atlasalign.plugin.source;

/** Verified-shaped coordinate maps used by plugin integration tests only. */
public final class RegionalCountMappingFixtures {
    private RegionalCountMappingFixtures() { }

    public static SourceCoordinateMapping scaleTwoPyramid() {
        return new SourceCoordinateMapping(100, 90, 200, 180,
                0, 1, 0, 2.0, 2.0, 0.5, 0.5,
                SourceCoordinateMapping.Basis.SAME_SERIES_PYRAMID,
                "synthetic test map; centre-aligned 2x pyramid");
    }
}
