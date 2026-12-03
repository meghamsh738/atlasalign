package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.junit.jupiter.api.Test;

final class RegionalCountServiceLateralityTest {
    @Test
    void unsureHalfKeepsImageAndSuggestedAtlasSidesButNeverClaimsBiologicalSide() {
        final var reflectedLeft = RegionalCountService.targetForHalf(
                SectionGeometry.IMAGE_LEFT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                ObservedAnatomicalHemisphere.UNSURE);
        assertEquals(RegionalCountSide.VisibleSide.IMAGE_LEFT,
                reflectedLeft.visibleSide());
        assertEquals(AtlasSide.RIGHT, reflectedLeft.atlasSide());
        assertEquals(ReviewerRoiSide.UNKNOWN, reflectedLeft.biologicalSide());

        final var directRight = RegionalCountService.targetForHalf(
                SectionGeometry.IMAGE_RIGHT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ObservedAnatomicalHemisphere.UNSURE);
        assertEquals(RegionalCountSide.VisibleSide.IMAGE_RIGHT,
                directRight.visibleSide());
        assertEquals(AtlasSide.RIGHT, directRight.atlasSide());
        assertEquals(ReviewerRoiSide.UNKNOWN, directRight.biologicalSide());
    }

    @Test
    void explicitBiologicalChoiceRemainsAvailableWhenOrientationIsConfirmed() {
        final var target = RegionalCountService.targetForHalf(
                SectionGeometry.IMAGE_LEFT_HALF,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                ObservedAnatomicalHemisphere.LEFT);
        assertEquals(AtlasSide.LEFT, target.atlasSide());
        assertEquals(RegionalCountSide.VisibleSide.IMAGE_LEFT,
                target.visibleSide());
        assertEquals(ReviewerRoiSide.LEFT, target.biologicalSide());
    }

    @Test
    void unsureHalfStillNeedsConfirmedOrientationToChooseAnAtlasSide() {
        assertThrows(IllegalArgumentException.class,
                () -> RegionalCountService.targetForHalf(
                        SectionGeometry.IMAGE_LEFT_HALF,
                        AtlasOrientation.UNCONFIRMED_PROVISIONAL_DIRECT,
                        ObservedAnatomicalHemisphere.UNSURE));
    }
}
