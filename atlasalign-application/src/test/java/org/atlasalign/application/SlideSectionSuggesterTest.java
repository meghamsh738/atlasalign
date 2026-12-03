package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SlideSectionSuggesterTest {

    private final SlideSectionSuggester suggester =
            new SlideSectionSuggester();

    @Test
    void fluorescentSectionsSharingOneScannedTileRemainSeparate() {
        int width = 260, height = 140;
        int[] pixels = new int[width * height];
        for (int y = 12; y < 128; y++) {
            for (int x = 10; x < 250; x++) {
                int sectionX = x < 130 ? 75 : 185;
                double radius = Math.hypot((x - sectionX) / 42.0, (y - 70) / 45.0);
                pixels[y * width + x] = radius <= 1 ? 50 + (x * y % 19) : 6 + x / 65;
            }
        }
        var result = suggester.suggest(pixels, width, height, width, height,
                new SlideSectionSuggester.Settings(SlideSectionSuggester.Polarity.AUTO, 800));
        assertEquals(2, result.suggestions().size());
        assertTrue(result.suggestions().get(0).sourceBounds().get(2).x() < 135);
        assertTrue(result.suggestions().get(1).sourceBounds().get(0).x() > 125);
    }

    @Test
    void thresholdsIndependentPreviewAndMapsComponentsToSourcePixelBounds() {
        final int width = 10;
        final int height = 8;
        final int[] pixels = new int[width * height];
        Arrays.fill(pixels, 240);
        fill(pixels, width, 1, 1, 3, 3, 20);
        pixels[8 * 2 + 8] = 20;

        final var result = suggester.suggest(pixels, width, height,
                30, 16, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.DARK_FOREGROUND, 10));

        assertEquals(1, result.suggestions().size());
        final var suggestion = result.suggestions().get(0);
        assertEquals(4, suggestion.previewComponentPixels());
        assertEquals(24.0, suggestion.approximateSourceArea());
        assertEquals(3.0, suggestion.sourceBounds().get(0).x());
        assertEquals(2.0, suggestion.sourceBounds().get(0).y());
        assertEquals(9.0, suggestion.sourceBounds().get(2).x());
        assertEquals(6.0, suggestion.sourceBounds().get(2).y());
        assertTrue(result.diagnostic().contains("accept each section explicitly"));
    }

    @Test
    void genericComponentTouchingRightAndBottomKeepsBoundsInsideOddSourceExtent() {
        final int previewWidth = 7;
        final int previewHeight = 7;
        final int sourceWidth = 29;
        final int sourceHeight = 29;
        final int[] pixels = new int[previewWidth * previewHeight];
        fill(pixels, previewWidth, 5, 5, 7, 7, 230);

        final var result = suggester.suggest(pixels, previewWidth,
                previewHeight, sourceWidth, sourceHeight,
                new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, 1));

        assertEquals(1, result.suggestions().size());
        final var bounds = result.suggestions().get(0).sourceBounds();
        assertEquals(sourceWidth, bounds.get(2).x());
        assertEquals(sourceHeight, bounds.get(2).y());
        assertTrue(bounds.stream().allMatch(point -> point.x() >= 0
                && point.x() <= sourceWidth && point.y() >= 0
                && point.y() <= sourceHeight));
    }

    @Test
    void automaticFluorescencePaddingStopsAtOddSourceExtent() {
        final int previewWidth = 35;
        final int previewHeight = 35;
        final int sourceWidth = 58;
        final int sourceHeight = 58;
        final int[] pixels = new int[previewWidth * previewHeight];
        fill(pixels, previewWidth, 8, 7, previewWidth, previewHeight, 180);

        final var result = suggester.suggest(pixels, previewWidth,
                previewHeight, sourceWidth, sourceHeight,
                new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.AUTO, 1));

        assertEquals(SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND,
                result.polarity());
        assertEquals(1, result.suggestions().size());
        final var bounds = result.suggestions().get(0).sourceBounds();
        assertEquals(sourceWidth, bounds.get(2).x());
        assertEquals(sourceHeight, bounds.get(2).y());
        assertTrue(bounds.stream().allMatch(point -> point.x() >= 0
                && point.x() <= sourceWidth && point.y() >= 0
                && point.y() <= sourceHeight));
    }

    @Test
    void polarityIsExplicitAndOrderIsTopToBottomThenLeftToRight() {
        final int width = 8;
        final int height = 6;
        final int[] pixels = new int[width * height];
        Arrays.fill(pixels, 15);
        fill(pixels, width, 5, 3, 7, 5, 230);
        fill(pixels, width, 1, 1, 3, 3, 230);

        final var bright = suggester.suggest(pixels, width, height, width,
                height, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, 1));
        final var dark = suggester.suggest(pixels, width, height, width,
                height, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.DARK_FOREGROUND, 1));

        assertEquals(2, bright.suggestions().size());
        assertEquals(1.0, bright.suggestions().get(0).sourceBounds().get(0).x());
        assertEquals(5.0, bright.suggestions().get(1).sourceBounds().get(0).x());
        assertTrue(dark.suggestions().get(0).approximateSourceArea()
                > bright.suggestions().get(0).approximateSourceArea());
    }

    @Test
    void readingOrderGroupsSlightlyMisalignedSectionsIntoRows() {
        final int width = 20;
        final int height = 16;
        final int[] pixels = new int[width * height];
        fill(pixels, width, 12, 1, 15, 4, 240);
        fill(pixels, width, 2, 3, 5, 6, 240);
        fill(pixels, width, 12, 11, 15, 14, 240);
        fill(pixels, width, 2, 12, 5, 15, 240);

        final var result = suggester.suggest(pixels, width, height, width,
                height, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, 1));

        assertEquals(4, result.suggestions().size());
        assertEquals(2.0, result.suggestions().get(0).sourceBounds().get(0).x());
        assertEquals(3.0, result.suggestions().get(0).sourceBounds().get(0).y());
        assertEquals(12.0, result.suggestions().get(1).sourceBounds().get(0).x());
        assertEquals(1.0, result.suggestions().get(1).sourceBounds().get(0).y());
        assertEquals(2.0, result.suggestions().get(2).sourceBounds().get(0).x());
        assertEquals(12.0, result.suggestions().get(2).sourceBounds().get(0).y());
        assertEquals(12.0, result.suggestions().get(3).sourceBounds().get(0).x());
        assertEquals(11.0, result.suggestions().get(3).sourceBounds().get(0).y());
    }

    @Test
    void rejectsUnboundedPreviewsAndReportsFlatInputWithoutInventingSections() {
        assertThrows(IllegalArgumentException.class, () -> suggester.suggest(
                new int[2_049], 2_049, 1, 2_049, 1,
                new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.DARK_FOREGROUND, 1)));
        final var flat = suggester.suggest(new int[] {90, 90, 90, 90},
                2, 2, 20, 20, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.DARK_FOREGROUND, 1));
        assertTrue(flat.suggestions().isEmpty());
        assertTrue(flat.diagnostic().contains("no intensity contrast"));
    }

    @Test
    void automaticFluorescenceKeepsDimTissueAndSeparatesSectionsAcrossANarrowBridge() {
        int width = 260, height = 135;
        int[] pixels = new int[width * height];
        fill(pixels, width, 15, 20, 102, 118, 35);
        fill(pixels, width, 27, 27, 86, 45, 220);
        fill(pixels, width, 30, 80, 79, 94, 210);
        fill(pixels, width, 121, 20, 214, 118, 39);
        fill(pixels, width, 135, 34, 202, 54, 225);
        fill(pixels, width, 144, 82, 197, 103, 200);
        fill(pixels, width, 101, 70, 122, 73, 35);
        int[] original = pixels.clone();
        var result = suggester.suggest(pixels, width, height, width*2, height*2,
                new SlideSectionSuggester.Settings(SlideSectionSuggester.Polarity.AUTO, 100));

        assertEquals(SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, result.polarity());
        assertEquals(2, result.suggestions().size());
        var first = result.suggestions().get(0).sourceBounds();
        var second = result.suggestions().get(1).sourceBounds();
        assertTrue(first.get(0).x() <= 30 && first.get(2).y() >= 236);
        assertTrue(first.get(2).x() < 242 && second.get(0).x() > 202);
        assertTrue(second.get(2).x() >= 428 && second.get(0).y() <= 40);
        org.junit.jupiter.api.Assertions.assertArrayEquals(original, pixels);
    }

    @Test
    void automaticFluorescenceGroupsAlignedFragmentAndExpandsCropBounds() {
        final int width = 160;
        final int height = 130;
        final int[] pixels = new int[width * height];
        fill(pixels, width, 30, 20, 110, 35, 180);
        fill(pixels, width, 30, 35, 45, 100, 180);
        fill(pixels, width, 95, 35, 110, 100, 180);
        // Detached tissue inside the open section, extending below its main crop.
        fill(pixels, width, 70, 78, 80, 110, 180);

        final var result = suggester.suggest(pixels, width, height,
                width, height, new SlideSectionSuggester.Settings(
                        SlideSectionSuggester.Polarity.AUTO, 1));

        assertEquals(1, result.suggestions().size());
        final var bounds = result.suggestions().get(0).sourceBounds();
        assertEquals(25.0, bounds.get(0).x());
        assertEquals(15.0, bounds.get(0).y());
        assertEquals(115.0, bounds.get(2).x());
        assertEquals(113.0, bounds.get(2).y());
    }

    @Test
    void automaticPolarityKeepsDarkSectionsOnBrightGlass() {
        int[] pixels = new int[100 * 80];
        Arrays.fill(pixels, 234);
        fill(pixels, 100, 22, 11, 65, 48, 36);
        var automatic = suggester.suggest(pixels, 100, 80, 200, 160,
                new SlideSectionSuggester.Settings(SlideSectionSuggester.Polarity.AUTO, 500));
        var explicit = suggester.suggest(pixels, 100, 80, 200, 160,
                new SlideSectionSuggester.Settings(SlideSectionSuggester.Polarity.DARK_FOREGROUND, 500));
        assertEquals(explicit, automatic);
    }

    @Test
    void cancellationStopsThresholdingAndComponentSearch() {
        final int[] pixels = new int[40 * 40];
        Arrays.fill(pixels, 255);
        Arrays.fill(pixels, 0, 20 * 40, 0);
        final var calls = new java.util.concurrent.atomic.AtomicInteger();

        assertThrows(java.util.concurrent.CancellationException.class,
                () -> suggester.suggest(pixels, 40, 40, 400, 400,
                        new SlideSectionSuggester.Settings(
                                SlideSectionSuggester.Polarity.DARK_FOREGROUND, 1),
                        () -> calls.incrementAndGet() > 50));
        assertFalse(calls.get() == 0);
    }

    private static void fill(final int[] pixels, final int width,
            final int left, final int top, final int right, final int bottom,
            final int value) {
        for (int y = top; y < bottom; y++) {
            Arrays.fill(pixels, y * width + left, y * width + right, value);
        }
    }
}
