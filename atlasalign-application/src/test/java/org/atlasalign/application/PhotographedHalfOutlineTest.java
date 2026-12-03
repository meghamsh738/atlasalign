package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

final class PhotographedHalfOutlineTest {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 110;

    @Test
    void preservesTheVisibleSideAndAnchorsOneGlobalPoseInBothOrientations() {
        final var classifier = new TissueGeometryClassifier();
        for (final boolean left : new boolean[] {true, false}) {
            final BinaryMask tissue = photographedHalf(left, false);
            final var edge = PhotographedHalfOutline.detect(tissue, classifier.classify(tissue)).orElseThrow();
            assertEquals(left ? SectionGeometry.IMAGE_LEFT_HALF : SectionGeometry.IMAGE_RIGHT_HALF,
                    edge.geometry().geometry());
            assertEquals(left ? 0.06 : -0.06, edge.slope(), 0.025);
            final var level = new AllenCoronalLevel(303);
            final var placed = new MaskRegistrationEngine().registerProvisionalHalfOutline(
                    atlasHalf(left), tissue, level, edge);
            assertEquals(level, placed.coronalLevel());
            assertEquals(RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE, placed.objectiveMode());
            assertTrue(placed.affine().determinant() > 0);
            assertTrue(placed.affineDice() > 0.85);
            for (final int y : new int[] {20, 75}) {
                final Point2D mapped = placed.affine().apply(new Point2D(79.5, y));
                assertEquals(edge.intercept() + edge.slope() * mapped.y(), mapped.x(), 1e-8);
            }
        }
    }

    @Test
    void abstainsForATornFullSectionSeparatePiecesAndAnAcquisitionEdge() {
        final var classifier = new TissueGeometryClassifier();
        final BinaryMask frameCut = photographedHalf(true, true);
        assertEquals(SectionGeometry.IMAGE_LEFT_HALF, classifier.classify(frameCut).geometry());
        assertTrue(PhotographedHalfOutline.detect(frameCut, classifier.classify(frameCut)).isEmpty());

        final boolean[] pixels = new boolean[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                pixels[y * WIDTH + x] = Math.hypot((x - 79.5) / 62, (y - 52.0) / 44) <= 1
                        && (Math.abs(x - 79.5) >= 4 || y < 25 || y > 75);
            }
        }
        final BinaryMask tornFull = BinaryMask.fromBooleans(WIDTH, HEIGHT, pixels);
        assertTrue(PhotographedHalfOutline.detect(tornFull, classifier.classify(tornFull)).isEmpty());
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 77; x <= 82; x++) {
                pixels[y * WIDTH + x] = false;
            }
        }
        final BinaryMask pieces = BinaryMask.fromBooleans(WIDTH, HEIGHT, pixels);
        assertEquals(2, classifier.classify(pieces).connectedComponentCount());
        assertTrue(PhotographedHalfOutline.detect(pieces, classifier.classify(pieces)).isEmpty());
    }

    private static BinaryMask photographedHalf(final boolean left, final boolean atFrame) {
        final boolean[] pixels = new boolean[WIDTH * HEIGHT];
        for (int y = 8; y <= 96; y++) {
            final double r = Math.sqrt(1 - Math.pow((y - 52.0) / 45, 2));
            final int medial = atFrame ? WIDTH - 1 : (int) Math.round(100 + 0.06 * (y - 52));
            final int gap = 49 <= y && y <= 54 ? 7 : 0;
            for (int x = medial - (int) Math.round(60 * r); x <= medial - gap; x++) {
                pixels[y * WIDTH + (left ? x : WIDTH - 1 - x)] = true;
            }
        }
        return BinaryMask.fromBooleans(WIDTH, HEIGHT, pixels);
    }

    private static BinaryMask atlasHalf(final boolean left) {
        final boolean[] pixels = new boolean[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                pixels[y * WIDTH + x] = ((x < WIDTH / 2) == left)
                        && Math.hypot((x - 79.5) / 59, (y - 52.0) / 45) <= 1;
            }
        }
        return BinaryMask.fromBooleans(WIDTH, HEIGHT, pixels);
    }
}
