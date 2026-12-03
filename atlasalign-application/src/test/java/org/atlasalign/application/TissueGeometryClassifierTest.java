package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.atlasalign.core.BinaryMask;
import org.junit.jupiter.api.Test;

class TissueGeometryClassifierTest {

    private final TissueGeometryClassifier classifier =
            new TissueGeometryClassifier();

    @Test
    void originalLevelCanUseTwoVerticallyStackedBilateralPieces() {
        final boolean[] tissue = new boolean[100 * 100];
        for (int y = 10; y < 90; y++) {
            for (int x = 15; x < 85; x++) {
                tissue[y * 100 + x] = y < 40 || y > 60;
            }
        }
        assertTrue(classifier.supportsStackedBilateralLevel(BinaryMask.fromBooleans(100, 100, tissue)));
        for (int y = 0; y < 100; y++) {
            java.util.Arrays.fill(tissue, y * 100 + 50, (y + 1) * 100, false);
        }
        assertFalse(classifier.supportsStackedBilateralLevel(BinaryMask.fromBooleans(100, 100, tissue)));
    }

    @Test
    void separatedLeftAndRightPiecesDoNotQualifyForStackedLevel() {
        final boolean[] tissue = new boolean[100 * 100];
        for (int y = 10; y < 90; y++) {
            for (int x = 10; x < 90; x++) {
                tissue[y * 100 + x] = x < 42 || x > 58;
            }
        }
        assertFalse(classifier.supportsStackedBilateralLevel(BinaryMask.fromBooleans(100, 100, tissue)));
    }

    @Test
    void recognizesTwoSubstantialSideBySidePiecesAndIgnoresSmallDebris() {
        final BinaryMask pieces = separatedLateralPieces(true);

        assertTrue(classifier.supportsDisjoinedLateralPieces(pieces));
        assertFalse(classifier.supportsStackedBilateralLevel(pieces));
    }

    @Test
    void disjoinedDetectorRejectsStackedPiecesAndSingleHalves() {
        final boolean[] stacked = new boolean[100 * 100];
        for (int y = 5; y < 45; y++) {
            for (int x = 25; x < 75; x++) {
                stacked[y * 100 + x] = true;
            }
        }
        for (int y = 55; y < 95; y++) {
            for (int x = 25; x < 75; x++) {
                stacked[y * 100 + x] = true;
            }
        }
        assertFalse(classifier.supportsDisjoinedLateralPieces(
                BinaryMask.fromBooleans(100, 100, stacked)));
        assertFalse(classifier.supportsDisjoinedLateralPieces(
                SyntheticMasks.imageRightHalf()));
    }

    @Test
    void paleBilateralOutlineDistinguishesAnIntactRimFromADeepTear() {
        final int w = 200, h = 140;
        final BinaryMask tissue = SyntheticMasks.create(w, h, (x, y) ->
                Math.pow((x - 100) / 76.0, 2) + Math.pow((y - 70) / 44.0, 2) <= 1);
        final BinaryMask stain = SyntheticMasks.create(w, h, (x, y) -> tissue.contains(x, y) && x % 20 < 5);
        final var primary = segmentation(stain, stain, TissueSupportDetectionMethod.SEGMENTATION_MASK);
        final var shape = classifier.classify(stain);
        final float[] pixels = new float[w * h];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = stain.contains(i % w, i / w) ? 40 : tissue.contains(i % w, i / w) ? 220 : 250;
        }
        assertEquals(tissue, PaleSectionOutline.suggest(pixels, primary, shape).orElseThrow());
        final float[] noisySlide = pixels.clone();
        for (int i = 0; i < noisySlide.length; i++) {
            if (!tissue.contains(i % w, i / w)) {
                noisySlide[i] = 215 + (i * 37 % 70);
            }
        }
        assertTrue(PaleSectionOutline.suggest(noisySlide, primary, shape).isEmpty());

        final float[] stainOnly = pixels.clone();
        for (int i = 0; i < stainOnly.length; i++) {
            if (!stain.contains(i % w, i / w)) {
                stainOnly[i] = 250;
            }
        }
        assertTrue(PaleSectionOutline.suggest(stainOnly, primary, shape).isEmpty());

        for (int y = 68; y <= 72; y++) {
            java.util.Arrays.fill(pixels, y * w, y * w + 65, 250);
        }
        assertTrue(PaleSectionOutline.suggest(pixels, primary, shape).isEmpty());
    }

    @Test
    void distinguishesFullAndImageSideHalfSections() {
        final TissueGeometryResult full =
                classifier.classify(SyntheticMasks.fullSection());
        final TissueGeometryResult left =
                classifier.classify(SyntheticMasks.imageLeftHalf());
        final TissueGeometryResult right =
                classifier.classify(SyntheticMasks.imageRightHalf());

        assertEquals(SectionGeometry.FULL, full.geometry());
        assertFalse(full.medialEdgeX().isPresent());
        assertEquals(SectionGeometry.IMAGE_LEFT_HALF, left.geometry());
        assertTrue(left.medialEdgeX().isPresent());
        assertEquals(SectionGeometry.IMAGE_RIGHT_HALF, right.geometry());
        assertTrue(right.medialEdgeX().isPresent());
        assertTrue(left.anatomicalLateralityRequiresConfirmation());
        assertTrue(right.anatomicalLateralityRequiresConfirmation());
    }

    @Test
    void recognizesHalfWithSlantedMedialEdgeAndSmallTear() {
        final TissueGeometryResult result = classifier.classify(
                slantedRightHalfWithSmallTear());

        assertEquals(SectionGeometry.IMAGE_RIGHT_HALF, result.geometry());
        assertTrue(result.imageLeftEdgeDispersion() > 0.025,
                "the raw medial-edge spread includes the tear");
        assertTrue(result.medialEdgeX().isPresent());
    }

    @Test
    void leavesDamagedTissueForHumanReview() {
        final TissueGeometryResult result =
                classifier.classify(SyntheticMasks.damagedSection());

        assertEquals(
                SectionGeometry.PARTIAL_OR_DAMAGED,
                result.geometry());
    }

    @Test
    void keepsSparseBilateralSectionUnderExplicitReview() {
        final TissueGeometryResult result = classifier.classify(
                SyntheticMasks.fullSectionWithBilateralSignalVoids());

        assertEquals(
                SectionGeometry.BILATERAL_REVIEW_REQUIRED,
                result.geometry());
        assertTrue(result.foregroundToBoundsFraction() < 0.62);
        assertTrue(result.anatomicalLateralityRequiresConfirmation());
        assertFalse(result.medialEdgeX().isPresent());
    }

    @Test
    void doesNotTreatUnilateralSignalLossAsComplete() {
        final TissueGeometryResult result = classifier.classify(
                SyntheticMasks.sectionWithUnilateralSignalLoss());

        assertEquals(
                SectionGeometry.PARTIAL_OR_DAMAGED,
                result.geometry());
    }

    @Test
    void fluorescenceSupportRescuesOnlyStrongFullGeometryWithBilateralPrimaryEdges() {
        final BinaryMask primary = sparseBilateralOuterSignal();
        final BinaryMask support = SyntheticMasks.fullSection();
        final TissueSegmentationResult segmentation = segmentation(
                primary,
                support,
                TissueSupportDetectionMethod.FLUORESCENCE_LOCAL_CONTRAST);

        assertEquals(SectionGeometry.PARTIAL_OR_DAMAGED,
                classifier.classify(primary).geometry());
        final TissueGeometryResult rescued =
                classifier.classifyAutomaticInitialization(segmentation);

        assertEquals(SectionGeometry.FULL, rescued.geometry());
        assertTrue(rescued.foregroundToBoundsFraction()
                >= 0.6538691251067112);
        assertTrue(rescued.bilateralMirroredOverlap()
                >= 0.7901669791805024);
        assertTrue(rescued.imageLeftEdgeDispersion() >= 0.035);
        assertTrue(rescued.imageRightEdgeDispersion() >= 0.035);
    }

    @Test
    void fluorescenceSupportCannotTurnHalfOrTornPrimaryIntoFull() {
        final BinaryMask support = SyntheticMasks.fullSection();
        final TissueSegmentationResult half = segmentation(
                SyntheticMasks.imageLeftHalf(),
                support,
                TissueSupportDetectionMethod.FLUORESCENCE_LOCAL_CONTRAST);
        final TissueSegmentationResult torn = segmentation(
                SyntheticMasks.damagedSection(),
                support,
                TissueSupportDetectionMethod.FLUORESCENCE_LOCAL_CONTRAST);

        assertEquals(SectionGeometry.IMAGE_LEFT_HALF,
                classifier.classifyAutomaticInitialization(half).geometry());
        assertEquals(SectionGeometry.PARTIAL_OR_DAMAGED,
                classifier.classifyAutomaticInitialization(torn).geometry());
    }

    @Test
    void cropOnlySupportCannotChangeAutomaticGeometry() {
        final TissueSegmentationResult segmentation = segmentation(
                SyntheticMasks.imageLeftHalf(),
                SyntheticMasks.fullSection(),
                TissueSupportDetectionMethod.SEGMENTATION_MASK);

        assertEquals(SectionGeometry.IMAGE_LEFT_HALF,
                classifier.classifyAutomaticInitialization(segmentation)
                        .geometry());
    }

    @Test
    void requiresAspectAtLeastOnePointTwoEightForFullSection() {
        assertEquals(
                SectionGeometry.PARTIAL_OR_DAMAGED,
                classifier.classify(
                        SyntheticMasks.denseWavySection(127, 5))
                        .geometry());
        assertEquals(
                SectionGeometry.FULL,
                classifier.classify(
                        SyntheticMasks.denseWavySection(128, 5))
                        .geometry());
        assertEquals(
                SectionGeometry.FULL,
                classifier.classify(
                        SyntheticMasks.denseWavySection(129, 5))
                        .geometry());
    }

    @Test
    void acceptsHighConfidenceBilateralGeometryBelowEdgeThreshold() {
        final TissueGeometryResult below = classifier.classify(
                SyntheticMasks.denseWavySection(128, 4));
        final TissueGeometryResult above = classifier.classify(
                SyntheticMasks.denseWavySection(128, 5));

        assertTrue(below.imageLeftEdgeDispersion() < 0.035);
        assertTrue(below.imageRightEdgeDispersion() < 0.035);
        assertTrue(below.foregroundToBoundsFraction()
                >= 0.6538691251067112);
        assertTrue(below.bilateralMirroredOverlap()
                >= 0.7901669791805024);
        assertEquals(SectionGeometry.FULL, below.geometry());
        assertTrue(above.imageLeftEdgeDispersion() > 0.035);
        assertTrue(above.imageRightEdgeDispersion() > 0.035);
        assertEquals(SectionGeometry.FULL, above.geometry());
    }

    @Test
    void acceptsHighConfidenceFullSectionWithOneFlatterOuterEdge() {
        final TissueGeometryResult result = classifier.classify(
                SyntheticMasks.denseAsymmetricEdgeSection());

        assertTrue(result.imageLeftEdgeDispersion() < 0.035);
        assertTrue(result.imageRightEdgeDispersion() > 0.035);
        assertTrue(result.foregroundToBoundsFraction()
                >= 0.6538691251067112);
        assertTrue(result.bilateralMirroredOverlap()
                >= 0.7901669791805024);
        assertEquals(1, result.connectedComponentCount());
        assertEquals(SectionGeometry.FULL, result.geometry());
    }

    @Test
    void pinsEveryHighConfidenceBilateralBoundary() {
        final double occupancy = 0.6538691251067112;
        final double overlap = 0.7901669791805024;

        assertTrue(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        1.28, occupancy, overlap, 0.85, 1));
        assertFalse(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        Math.nextDown(1.28), occupancy,
                        overlap, 0.85, 1));
        assertFalse(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        1.28, Math.nextDown(occupancy),
                        overlap, 0.85, 1));
        assertFalse(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        1.28, occupancy,
                        Math.nextDown(overlap), 0.85, 1));
        assertFalse(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        1.28, occupancy, overlap,
                        Math.nextDown(0.85), 1));
        assertFalse(TissueGeometryClassifier
                .isHighConfidenceBilateralFullSection(
                        1.28, occupancy, overlap, 0.85, 2));
    }

    @Test
    void pinsEveryCompactPosteriorBoundary() {
        final double aspect = 1.20;
        final double occupancy = 0.65;
        final double overlap = 0.80;
        final double balance = 0.95;
        final double edge = 0.05;

        assertTrue(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, overlap, balance, edge, edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                Math.nextDown(aspect), occupancy,
                overlap, balance, edge, edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, Math.nextDown(occupancy),
                overlap, balance, edge, edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, Math.nextDown(overlap),
                balance, edge, edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, overlap,
                Math.nextDown(balance), edge, edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, overlap, balance,
                Math.nextDown(edge), edge, 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, overlap, balance,
                edge, Math.nextDown(edge), 1));
        assertFalse(TissueGeometryClassifier.isCompactPosteriorFullSection(
                aspect, occupancy, overlap, balance, edge, edge, 2));
    }

    @Test
    void pinsEveryVeryCompactPosteriorBoundary() {
        final double minimumAspect = 1.15;
        final double maximumAspect = 1.20;
        final double edge = 0.05;
        final double occupancy = 0.60;
        final double overlap = 0.735;
        final double balance = 0.88;
        final double maximumAdded = 0.06;

        assertTrue(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 1,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        Math.nextDown(minimumAspect), edge, edge, 1,
                        occupancy, overlap, balance, maximumAdded));
        assertTrue(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        Math.nextDown(maximumAspect), edge, edge, 1,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        maximumAspect, edge, edge, 1,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, Math.nextDown(edge), edge, 1,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, Math.nextDown(edge), 1,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 2,
                        occupancy, overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 1,
                        Math.nextDown(occupancy),
                        overlap, balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 1,
                        occupancy, Math.nextDown(overlap),
                        balance, maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 1,
                        occupancy, overlap,
                        Math.nextDown(balance), maximumAdded));
        assertFalse(TissueGeometryClassifier
                .isVeryCompactPosteriorFullSection(
                        minimumAspect, edge, edge, 1,
                        occupancy, overlap, balance,
                        Math.nextUp(maximumAdded)));
    }

    @Test
    void reportsEnvelopeMeasurementsWithoutChangingInput() {
        final BinaryMask input = SyntheticMasks
                .fullSectionWithBilateralSignalVoids();
        final var before = input.copyBits();

        final TissueEnvelopeMeasurements result =
                classifier.envelopeMeasurements(input);

        assertEquals(before, input.copyBits());
        assertTrue(result.foregroundToBoundsFraction()
                >= classifier.classify(input)
                        .foregroundToBoundsFraction());
        assertTrue(result.addedPreviewFraction() > 0);
    }

    @Test
    void doesNotPromoteDenseSymmetricDisconnectedLowDispersionMask() {
        final TissueGeometryResult result = classifier.classify(
                SyntheticMasks.denseDisconnectedLowDispersionSection());

        assertTrue(result.imageLeftEdgeDispersion() < 0.035);
        assertTrue(result.imageRightEdgeDispersion() < 0.035);
        assertTrue(result.foregroundToBoundsFraction()
                >= 0.6538691251067112);
        assertTrue(result.bilateralMirroredOverlap()
                >= 0.7901669791805024);
        assertEquals(2, result.connectedComponentCount());
        assertEquals(
                SectionGeometry.PARTIAL_OR_DAMAGED,
                result.geometry());
    }

    @Test
    void reviewsDenseFullGeometryAtExactFivePercentFragmentBoundary() {
        final TissueGeometryResult below = classifier.classify(
                fragmentedDenseSection(20));
        final TissueGeometryResult exact = classifier.classify(
                fragmentedDenseSection(19));

        assertEquals(2, below.connectedComponentCount());
        assertEquals(1, below.substantialComponentCount());
        assertEquals(SectionGeometry.FULL, below.geometry());
        assertEquals(2, exact.connectedComponentCount());
        assertEquals(2, exact.substantialComponentCount());
        assertEquals(
                SectionGeometry.BILATERAL_REVIEW_REQUIRED,
                exact.geometry());
    }

    @Test
    void acceptsMasksWhoseComponentsAreAllBelowFivePercent() {
        final BinaryMask fragments = SyntheticMasks.create(
                100, 100, (x, y) -> {
                    if ((x - 10) % 15 != 0
                            || (y - 10) % 15 != 0) {
                        return false;
                    }
                    return x >= 10 && x <= 70
                            && y >= 10 && y <= 70;
                });

        final TissueGeometryResult result =
                classifier.classify(fragments);

        assertEquals(25, result.connectedComponentCount());
        assertEquals(0, result.substantialComponentCount());
        assertEquals(
                SectionGeometry.PARTIAL_OR_DAMAGED,
                result.geometry());
    }

    private static BinaryMask fragmentedDenseSection(
            final int gapY) {
        final int width = 128;
        final int height = gapY + 2;
        return SyntheticMasks.create(width, height, (x, y) -> {
            if (y == gapY) {
                return false;
            }
            final int left = y % 2 == 0 ? 5 : 15;
            return x >= left && x < left + 100;
        });
    }

    private static BinaryMask slantedRightHalfWithSmallTear() {
        final int width = 260;
        final int height = 260;
        return SyntheticMasks.create(width, height, (x, y) -> {
            final int slantedCut = 30 + (int) Math.round(
                    26.0 * y / (height - 1));
            final boolean tear = y >= 119 && y <= 125;
            final int left = slantedCut + (tear ? 25 : 0);
            final double vertical = y - (height - 1) * 0.5;
            final int outer = 245 - (int) Math.round(
                    0.008 * vertical * vertical);
            return x >= left && x <= outer;
        });
    }

    private static BinaryMask separatedLateralPieces(
            final boolean includeDebris) {
        final int width = 100;
        final int height = 100;
        return SyntheticMasks.create(width, height, (x, y) -> {
            final boolean left = x >= 8 && x <= 47
                    && y >= 14 && y <= 84;
            final boolean right = x >= 53 && x <= 92
                    && y >= 20 && y <= 90;
            final boolean debris = includeDebris && x == 49
                    && y >= 40 && y <= 52;
            return left || right || debris;
        });
    }

    private static BinaryMask sparseBilateralOuterSignal() {
        final BinaryMask full = SyntheticMasks.fullSection();
        final boolean[] pixels = new boolean[
                SyntheticMasks.WIDTH * SyntheticMasks.HEIGHT];
        for (int y = 0; y < SyntheticMasks.HEIGHT; y++) {
            if (y % 3 == 0) {
                for (int x = 0; x < SyntheticMasks.WIDTH; x++) {
                    if (full.contains(x, y)) {
                        pixels[y * SyntheticMasks.WIDTH + x] = true;
                        break;
                    }
                }
                for (int x = SyntheticMasks.WIDTH - 1; x >= 0; x--) {
                    if (full.contains(x, y)) {
                        pixels[y * SyntheticMasks.WIDTH + x] = true;
                        break;
                    }
                }
            }
            for (int x = 0; x < SyntheticMasks.WIDTH; x++) {
                if (full.contains(x, y) && (x * 11 + y * 7) % 37 == 0) {
                    pixels[y * SyntheticMasks.WIDTH + x] = true;
                }
            }
        }
        return BinaryMask.fromBooleans(
                SyntheticMasks.WIDTH, SyntheticMasks.HEIGHT, pixels);
    }

    private static TissueSegmentationResult segmentation(
            final BinaryMask primary,
            final BinaryMask support,
            final TissueSupportDetectionMethod supportMethod) {
        final List<TissueSegmentationCandidateDiagnostic> candidates =
                List.of(
                        candidate(TissueSegmentationMethod.ORDINARY_OTSU),
                        candidate(TissueSegmentationMethod.PERCENTILE_CLIPPED_OTSU),
                        candidate(TissueSegmentationMethod.ORDINARY_MULTI_OTSU),
                        candidate(TissueSegmentationMethod.PERCENTILE_CLIPPED_MULTI_OTSU));
        return new TissueSegmentationResult(
                primary,
                TissuePolarity.DARK_ON_BRIGHT,
                0.5f,
                0.25,
                1,
                0,
                TissueSegmentationMethod.ORDINARY_OTSU,
                0,
                1,
                false,
                0,
                candidates,
                List.of(),
                support,
                supportMethod);
    }

    private static TissueSegmentationCandidateDiagnostic candidate(
            final TissueSegmentationMethod method) {
        return new TissueSegmentationCandidateDiagnostic(
                method,
                TissuePolarity.DARK_ON_BRIGHT,
                0.5f,
                Optional.empty(),
                0,
                1,
                false,
                0.25,
                1,
                0,
                Optional.empty(),
                Optional.empty(),
                0,
                Optional.empty());
    }
}
