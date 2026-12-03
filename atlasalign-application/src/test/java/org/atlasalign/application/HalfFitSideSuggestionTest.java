package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.junit.jupiter.api.Test;

class HalfFitSideSuggestionTest {

    @Test
    void directSuggestionMapsImageSideToTheSameAtlasSide() {
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT),
                suggest(SectionGeometry.IMAGE_LEFT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ObservedAnatomicalHemisphere.UNSURE));
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.RIGHT),
                suggest(SectionGeometry.IMAGE_RIGHT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ObservedAnatomicalHemisphere.UNSURE));
    }

    @Test
    void reflectedSuggestionReversesTheAtlasSide() {
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.RIGHT),
                suggest(SectionGeometry.IMAGE_LEFT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                        ObservedAnatomicalHemisphere.UNSURE));
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT),
                suggest(SectionGeometry.IMAGE_RIGHT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                        ObservedAnatomicalHemisphere.UNSURE));
    }

    @Test
    void explicitAnatomicalChoiceTakesPriorityOverTheImageSideSuggestion() {
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT),
                suggest(SectionGeometry.IMAGE_RIGHT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ObservedAnatomicalHemisphere.LEFT));
        assertEquals(Optional.of(ManualHemisphereWarp2D.AtlasSide.RIGHT),
                suggest(SectionGeometry.IMAGE_LEFT_HALF,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                        ObservedAnatomicalHemisphere.RIGHT));
    }

    @Test
    void refusesToGuessWhenGeometryOrientationOrObservedSideIsAmbiguous() {
        assertFalse(suggest(SectionGeometry.IMAGE_LEFT_HALF,
                AtlasOrientation.UNCONFIRMED_PROVISIONAL_DIRECT,
                ObservedAnatomicalHemisphere.UNSURE).isPresent());
        assertFalse(suggest(SectionGeometry.PARTIAL_OR_DAMAGED,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ObservedAnatomicalHemisphere.UNSURE).isPresent());
        assertFalse(suggest(SectionGeometry.IMAGE_LEFT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ObservedAnatomicalHemisphere.BOTH).isPresent());
    }

    @Test
    void reportsSuggestedSideWithoutClaimingItWasReviewerConfirmed() {
        assertTrue(HalfFitSideSuggestion.isSuggested(
                SectionGeometry.IMAGE_RIGHT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ObservedAnatomicalHemisphere.UNSURE));
        assertFalse(HalfFitSideSuggestion.isSuggested(
                SectionGeometry.IMAGE_RIGHT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ObservedAnatomicalHemisphere.RIGHT));
    }

    private static Optional<ManualHemisphereWarp2D.AtlasSide> suggest(
            final SectionGeometry geometry,
            final AtlasOrientation orientation,
            final ObservedAnatomicalHemisphere observed) {
        return HalfFitSideSuggestion.atlasSideFor(
                geometry, orientation, observed);
    }
}
