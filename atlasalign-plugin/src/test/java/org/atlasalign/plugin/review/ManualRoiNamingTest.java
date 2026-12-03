package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.junit.jupiter.api.Test;

class ManualRoiNamingTest {

    @Test
    void automaticNameIncludesSectionRegistrationChannelRegionAndSide() {
        assertEquals("Section 4 · C2 · DG · Right",
                ManualRoiNaming.suggestion("Section 4", 2, "DG",
                        ReviewerRoiSide.RIGHT));
    }

    @Test
    void duplicateAutomaticNamesGetTheNextUnusedSuffix() {
        final String suggestion = "Section 4 · C2 · DG · Left";

        assertEquals(suggestion + " 3",
                ManualRoiNaming.uniqueSuggestion(suggestion,
                        List.of(suggestion, suggestion + " 2")));
        assertEquals(suggestion,
                ManualRoiNaming.uniqueSuggestion(suggestion,
                        List.of("A different custom name")));
    }

    @Test
    void customNewNameIsKeptWhenAutomaticNamingIsOff() {
        assertEquals("My hand-labelled DG outline",
                ManualRoiNaming.forNewRoi(false,
                        "My hand-labelled DG outline",
                        "Section 4 · C2 · CTX · Right"));
    }
}
