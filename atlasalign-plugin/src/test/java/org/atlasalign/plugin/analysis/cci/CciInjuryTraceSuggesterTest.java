package org.atlasalign.plugin.analysis.cci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import org.atlasalign.core.CalibrationMetadata;
import org.junit.jupiter.api.Test;

class CciInjuryTraceSuggesterTest {

    private static final CalibrationMetadata CALIBRATION =
            new CalibrationMetadata(1, 1, Double.NaN, Double.NaN,
                    "pixels", "");

    @Test
    void bilateralProposalSplitsVisibleForegroundAndReflectsOnlyReference() {
        final BufferedImage preview = bilateralImage();

        final var suggestion = CciInjuryTraceSuggester.suggest(preview,
                preview.getWidth(), preview.getHeight(),
                CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE,
                CciInjuryTraceSuggester.ImageSide.LEFT, null, CALIBRATION,
                () -> false);

        assertNotNull(suggestion.proposedMidline());
        assertTrue(suggestion.observed().containsSourcePixel(22, 40));
        assertFalse(suggestion.observed().containsSourcePixel(70, 40));
        assertTrue(suggestion.referenceSource().containsSourcePixel(70, 40));
        assertFalse(suggestion.referenceSource().containsSourcePixel(22, 40));
        assertFalse(suggestion.observed().containsSourcePixel(33, 39),
                "the white internal gap should not be filled into the visible mask");
        assertTrue(suggestion.mirroredReference().generatedMirror()
                .containsSourcePixel(22, 40));
        assertTrue(suggestion.notices().stream().anyMatch(text ->
                text.contains("not a validated anatomical match")));
    }

    @Test
    void oneHemisphereProposalContainsOnlyVisibleTissueAndFlagsMissingReference() {
        final BufferedImage preview = blankImage(100, 80);
        final Graphics2D graphics = preview.createGraphics();
        graphics.setColor(new Color(70, 45, 100));
        graphics.fillOval(18, 12, 47, 61);
        graphics.dispose();

        final var suggestion = CciInjuryTraceSuggester.suggest(preview,
                preview.getWidth(), preview.getHeight(),
                CciInjuryTraceSuggester.Coverage.SINGLE_HEMISPHERE, null,
                null, CALIBRATION, () -> false);

        assertNotNull(suggestion.observed());
        assertTrue(suggestion.observed().containsSourcePixel(40, 40));
        assertFalse(suggestion.observed().containsSourcePixel(5, 5));
        assertNull(suggestion.referenceSource());
        assertNull(suggestion.mirroredReference());
        assertNull(suggestion.proposedMidline());
        assertTrue(suggestion.notices().stream().anyMatch(text ->
                text.contains("No contralateral reference or midline")));
        assertTrue(suggestion.notices().stream().anyMatch(text ->
                text.contains("not labeled as cavities or tears")));
    }

    @Test
    void bilateralProposalRequiresDisplayedSideAndAStableTwoSidedMask() {
        final BufferedImage preview = blankImage(80, 60);
        final Graphics2D graphics = preview.createGraphics();
        graphics.setColor(new Color(60, 50, 90));
        graphics.fillOval(12, 10, 50, 38);
        graphics.dispose();

        assertThrows(IllegalArgumentException.class,
                () -> CciInjuryTraceSuggester.suggest(preview, 80, 60,
                        CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE,
                        null, null, CALIBRATION, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> CciInjuryTraceSuggester.suggest(preview, 80, 60,
                        CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE,
                        CciInjuryTraceSuggester.ImageSide.RIGHT, null,
                        CALIBRATION, () -> false));
    }

    @Test
    void blankOrLowContrastPreviewFailsClosedForManualTracing() {
        final BufferedImage blank = blankImage(96, 72);
        final Graphics2D graphics = blank.createGraphics();
        graphics.setColor(new Color(252, 252, 252));
        graphics.fillRect(0, 0, 12, 12);
        graphics.dispose();

        final IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> CciInjuryTraceSuggester.suggest(blank, 96, 72,
                        CciInjuryTraceSuggester.Coverage.SINGLE_HEMISPHERE,
                        null, null, CALIBRATION, () -> false));
        assertTrue(error.getMessage().contains("No clear tissue foreground"));
    }

    private static BufferedImage bilateralImage() {
        final BufferedImage image = blankImage(100, 80);
        final Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(60, 42, 88));
        graphics.fillOval(13, 12, 36, 60);
        graphics.fillOval(51, 12, 36, 60);
        graphics.setColor(Color.WHITE);
        graphics.fillOval(29, 35, 8, 8);
        graphics.dispose();
        return image;
    }

    private static BufferedImage blankImage(int width, int height) {
        final BufferedImage image = new BufferedImage(width, height,
                BufferedImage.TYPE_INT_RGB);
        final Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return image;
    }
}
