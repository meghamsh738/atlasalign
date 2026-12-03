package org.atlasalign.plugin.review;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
class CalculationProgressTest {
    @Test void realWorkIsMonotoneAndOnlySuccessfulCompletionReaches100() {
        var progress = new CalculationProgress();
        long first = progress.begin("Interior");
        progress.update(first, 60, "Solving");
        progress.update(first, 20, "Checking");
        assertEquals(60, progress.snapshot().percent());
        progress.update(first, 100, "Checking");
        assertEquals(99, progress.snapshot().percent());
        progress.cancel();
        var cancelled = progress.snapshot();
        assertFalse(cancelled.running());
        assertEquals(99, cancelled.percent());
        progress.update(first, 100, "Late callback");
        progress.finish(first, true, "Late completion");
        assertEquals(cancelled, progress.snapshot());
        long next = progress.begin("Border");
        progress.finish(first, true, "Stale result");
        assertEquals(0, progress.snapshot().percent());
        assertTrue(progress.snapshot().running());
        progress.finish(next, true, "Preview ready");
        assertEquals(100, progress.snapshot().percent());
        assertFalse(progress.snapshot().running());
        assertTrue(progress.snapshot().elapsedSeconds() >= 0);
    }
}
