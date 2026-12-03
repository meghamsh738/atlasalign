package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ConstrainedSingularValuesTest {
    @Test
    void compressedTriangleRetainsOrderedPositiveStretches() {
        final var result = ConstrainedSingularValues.nearest(.2, .15, .23, .33, 2.8, 2.7);
        assertTrue(result.major() >= result.minor());
        assertEquals(.23, result.major() * result.minor(), 1e-12);
        assertTrue(result.minor() >= .33);
    }

    @Test
    void projectionIsFeasibleAndNoWorseThanAnIndependentDenseSearch() {
        final var random = new Random(2189);
        for (int sample = 0; sample < 250; sample++) {
            final double major = random.nextDouble() * 4;
            final double minor = (random.nextDouble() * 2 - 1) * major;
            final var result = ConstrainedSingularValues.nearest(major, minor, .23, .33, 2.8, 2.7);
            assertTrue(result.minor() <= result.major() + 1e-12);
            assertTrue(result.minor() >= .33 - 1e-12);
            assertTrue(result.major() <= 2.8 + 1e-12);
            assertTrue(result.major() / result.minor() <= 2.7 + 1e-12);
            assertTrue(result.major() * result.minor() >= .23 - 1e-12);
            final double cost = squared(result.major() - major) + squared(result.minor() - minor);
            for (int step = 0; step <= 10000; step++) {
                final double s = Math.sqrt(.23) + (2.8 - Math.sqrt(.23)) * step / 10000;
                final double t = Math.max(Math.max(.33, Math.max(.23 / s, s / 2.7)), Math.min(s, minor));
                assertTrue(cost <= squared(s - major) + squared(t - minor) + 1e-10);
            }
        }
    }

    private static double squared(double value) {
        return value * value;
    }
}
