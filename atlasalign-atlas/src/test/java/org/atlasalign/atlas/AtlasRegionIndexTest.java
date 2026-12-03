package org.atlasalign.atlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AtlasRegionIndexTest {

    private static final List<AtlasRegion> REGIONS = List.of(
            new AtlasRegion(1, "root", "Mouse brain", null, 3,
                    List.of(2), "FFFFFF"),
            new AtlasRegion(2, "HPF", "Hippocampal formation", 1, 3,
                    List.of(3, 5), "7C5A12"),
            new AtlasRegion(3, "DG", "Dentate gyrus", 2, 3,
                    List.of(4)),
            new AtlasRegion(4, "DG-sg",
                    "Dentate gyrus, granule cell layer", 3, 3,
                    List.of()),
            new AtlasRegion(5, "CA1", "Field CA1", 2, 3,
                    List.of()));

    @Test
    void ranksExactNamesBeforePrefixesAndWordMatches() {
        final AtlasRegionIndex index = new AtlasRegionIndex(REGIONS);

        assertEquals(3, index.search("DG", 10).get(0).id());
        assertEquals(3, index.search("Dentate gyrus", 10).get(0).id());
        assertEquals(2, index.search("hippo", 10).get(0).id());
        assertEquals(List.of(4), index.search("granule cell", 10).stream()
                .map(AtlasRegion::id).toList());
    }

    @Test
    void exposesFullParentPathAndRecognizesPresentDescendants() {
        final AtlasRegionIndex index = new AtlasRegionIndex(REGIONS);

        assertEquals("root — Mouse brain › HPF — Hippocampal formation"
                        + " › DG — Dentate gyrus",
                index.metadata(4).parentPathDisplay());
        assertEquals(List.of(4), index.metadata(4).subtreeRegionIds());
        assertTrue(index.includesPresentRegion(2, Set.of(4)),
                "an ancestor is present when any descendant label is on the slice");
        assertFalse(index.includesPresentRegion(5, Set.of(4)));
    }

    @Test
    void legacySixArgumentRegionHasNoInventedColor() {
        final AtlasRegion region = new AtlasRegion(
                99, "legacy", "Legacy test region", 1, 3, List.of());

        assertNull(region.colorHexTriplet());
        assertEquals("7C5A12", new AtlasRegionIndex(REGIONS)
                .region(2).colorHexTriplet());
    }
}
