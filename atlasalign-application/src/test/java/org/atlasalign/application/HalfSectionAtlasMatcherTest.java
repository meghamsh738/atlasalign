package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

final class HalfSectionAtlasMatcherTest {
    private static final int ATLAS_WIDTH = 94;
    private static final int HEIGHT = 90;
    private static final int MATCH_LEVEL = 316;

    @Test
    void findsEitherVisibleHalfWithRotationAndPreservesPreviewPixels() {
        for (final boolean isLeft : new boolean[] {true, false}) {
            final ExpectedHalf test = renderHalf(isLeft);
            final float[] before = test.pixels.clone();
            final var match = new HalfSectionAtlasMatcher().match(
                    test.pixels, test.mask, HalfSectionAtlasMatcherTest::atlas).orElseThrow();
            assertEquals(new AllenCoronalLevel(MATCH_LEVEL), match.level());
            assertEquals(isLeft ? SectionGeometry.IMAGE_LEFT_HALF : SectionGeometry.IMAGE_RIGHT_HALF,
                    match.geometry());
            assertTrue(match.affineDice() > 0.93);
            final Point2D projected = match.affine().apply(test.atlasCenter);
            assertEquals(39, projected.x(), 2.5);
            assertEquals(44, projected.y(), 2.5);
            assertTrue(match.affine().determinant() > 0);
            assertTrue(Arrays.equals(before, test.pixels));
        }
    }

    @Test
    void cropEdgeLeavesTheHemispherePlacementAnchoredToVisibleFeatures() {
        final ExpectedHalf whole = renderHalf(true);
        final int cropFromTop = 2 * (whole.mask.bounds().minimumY() + 4);
        final int width = 2 * whole.mask.width();
        final int height = 2 * whole.mask.height() - cropFromTop;
        final float[] pixels = new float[width * height];
        final boolean[] mask = new boolean[pixels.length];
        for (int y = 0; y < height; y++) {
            final int previousY = (y + cropFromTop) / 2;
            for (int x = 0; x < width; x++) {
                final int previousX = x / 2;
                pixels[y * width + x] = whole.pixels[previousY * whole.mask.width() + previousX];
                mask[y * width + x] = whole.mask.contains(previousX, previousY);
            }
        }
        final BinaryMask observed = BinaryMask.fromBooleans(width, height, mask);
        assertEquals(0, observed.bounds().minimumY(), "The outline must reach the artificial crop edge");
        final var match = new HalfSectionAtlasMatcher()
                .match(pixels, observed, HalfSectionAtlasMatcherTest::atlas).orElseThrow();
        assertEquals(SectionGeometry.IMAGE_LEFT_HALF, match.geometry());
        assertEquals(new AllenCoronalLevel(MATCH_LEVEL), match.level());
        assertTrue(match.affineDice() > 0.90);
        final Point2D projected = match.affine().apply(whole.atlasCenter);
        assertEquals(78.5, projected.x(), 4);
        assertEquals(88.5 - cropFromTop, projected.y(), 4);
    }

    @Test
    void abstainsWhenTheCropIsFilledOrHasNoInternalContrast() {
        final boolean[] overfilled = new boolean[64 * 64];
        Arrays.fill(overfilled, true);
        final AtomicInteger loaded = new AtomicInteger();
        final var matcher = new HalfSectionAtlasMatcher();
        assertTrue(matcher.match(new float[overfilled.length],
                BinaryMask.fromBooleans(64, 64, overfilled), level -> {
                    loaded.incrementAndGet();
                    return atlas(level);
                }).isEmpty());
        assertEquals(0, loaded.get());

        final ExpectedHalf half = renderHalf(true);
        assertTrue(matcher.match(new float[half.pixels.length], half.mask,
                HalfSectionAtlasMatcherTest::atlas).isEmpty());
    }

    @Test
    void concordantObservedHalfResolvesCloseScoreOnlyWhenBothImageFeaturesWin() {
        final SectionGeometry left = SectionGeometry.IMAGE_LEFT_HALF;
        final var supported = new HalfSectionAtlasMatcher.Rating(1.02, 0.92, 0.39);
        final var opposite = new HalfSectionAtlasMatcher.Rating(0.93, 0.89, 0.29);
        final var full = new HalfSectionAtlasMatcher.Rating(0.98, 0.88, 0.36);
        assertFalse(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.empty(), supported, opposite, full));
        assertFalse(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.of(SectionGeometry.IMAGE_RIGHT_HALF),
                supported, opposite, full));
        assertTrue(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.of(left), supported, opposite, full));
        assertFalse(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.of(left), supported, opposite,
                new HalfSectionAtlasMatcher.Rating(0.98, 0.93, 0.36)));
        assertFalse(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.of(left), supported, opposite,
                new HalfSectionAtlasMatcher.Rating(0.98, 0.88, 0.40)));
        assertFalse(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.of(left),
                new HalfSectionAtlasMatcher.Rating(1.02, 0.84, 0.39), opposite, full));
        assertTrue(HalfSectionAtlasMatcher.supportedHalfProfile(left, Optional.empty(),
                new HalfSectionAtlasMatcher.Rating(1.08, 0.92, 0.39), opposite, full));
    }

    @Test
    void usesReviewOnlyCoronalProvenanceWithoutADeepSlicePrediction() {
        final InitialPlaneProposal proposal = InitialPlaneProposal.halfSectionAtlasMatch(
                new AllenCoronalLevel(MATCH_LEVEL));
        final var eligibility = AutomaticAlignmentEligibility.evaluate(proposal, SectionGeometry.IMAGE_RIGHT_HALF,
                SyntheticPixelReviewPolicy.NO_SYNTHETIC_PIXELS, Optional.empty(),
                ReviewPreviewDimensions.capture(1, 1, new float[] {0}));
        assertEquals(InitialPlaneSource.HALF_SECTION_ATLAS_MATCH, proposal.source());
        assertEquals(AutomaticEligibilityStatus.REVIEW_ONLY, eligibility.status());
        assertTrue(proposal.prediction().isEmpty());
        assertFalse(AutomaticPlaneInitialization.from(proposal, eligibility).predictionApplied());
        assertTrue(new TissueGeometryClassifier().classify(renderHalf(true).mask)
                .anatomicalLateralityRequiresConfirmation());
    }

    private static HalfSectionAtlasMatcher.AtlasProfile atlas(final int level) {
        final boolean[] tissue = new boolean[ATLAS_WIDTH * HEIGHT];
        final int[] intensity = new int[tissue.length];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < ATLAS_WIDTH; x++) {
                final int distance = x < ATLAS_WIDTH / 2 ? 46 - x : x - 47;
                final double vertical = (y - 43) / 35.0;
                final double radius = Math.sqrt(Math.max(0, 1 - vertical * vertical));
                final double bounds = radius * (25 + 5 * Math.sin(y / 11.0));
                final int i = y * ATLAS_WIDTH + x;
                tissue[i] = Math.abs(vertical) < 1 && distance <= bounds;
                final double pattern = level == MATCH_LEVEL
                        ? Math.sin(distance * 0.45 + y * 0.14)
                            + Math.sin(distance * 0.38 - y * 0.41)
                            + Math.cos((distance - 12) * 0.055 * (y - 42))
                        : Math.sin(y * 0.64) + Math.sin(y * 0.35);
                intensity[i] = (int) (110 + 27 * pattern);
            }
        }
        return new HalfSectionAtlasMatcher.AtlasProfile(
                BinaryMask.fromBooleans(ATLAS_WIDTH, HEIGHT, tissue), intensity);
    }

    private static ExpectedHalf renderHalf(final boolean left) {
        final int width = 79;
        final float[] pixels = new float[width * HEIGHT];
        final boolean[] tissue = new boolean[pixels.length];
        final var atlas = atlas(MATCH_LEVEL);
        final int[] intensity = atlas.intensity();
        final int centerX = left ? 36 : 57;
        final double angle = Math.toRadians(left ? 17 : -14);
        final double cosine = Math.cos(angle);
        final double sine = Math.sin(angle);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < width; x++) {
                final int atlasX = (int) Math.round(centerX + cosine * (x - 39) + sine * (y - 44));
                final int atlasY = (int) Math.round(43 - sine * (x - 39) + cosine * (y - 44));
                final int i = y * width + x;
                tissue[i] = atlas.tissue().contains(atlasX, atlasY)
                        && ((atlasX < ATLAS_WIDTH / 2) == left);
                if (tissue[i]) {
                    pixels[i] = 255 - intensity[atlasY * ATLAS_WIDTH + atlasX];
                }
            }
        }
        return new ExpectedHalf(pixels, BinaryMask.fromBooleans(width, HEIGHT, tissue), new Point2D(centerX, 43));
    }

    private record ExpectedHalf(float[] pixels, BinaryMask mask, Point2D atlasCenter) {}
}
