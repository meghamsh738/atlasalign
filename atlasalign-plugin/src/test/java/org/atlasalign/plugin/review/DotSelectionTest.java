package org.atlasalign.plugin.review;
import static org.junit.jupiter.api.Assertions.*;
import java.awt.Point;
import java.util.Map;
import java.util.Set;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;
class DotSelectionTest {
    @Test void reversedRectangleIncludesEdgesAndSupportsAdditiveSelectionAndCancel() {
        var points = Map.of("a", new Point2D(10, 10), "b", new Point2D(20, 20), "c", new Point2D(35, 30));
        var selection = new DotSelection();
        selection.begin(new Point(20, 20), false);
        selection.drag(new Point(10, 10));
        assertTrue(selection.ids().isEmpty(), "rectangle preview is not a committed selection");
        selection.finish(new Point(10, 10), points);
        assertEquals(Set.of("a", "b"), selection.ids());
        selection.begin(new Point(30, 25), true);
        selection.finish(new Point(40, 35), points);
        assertEquals(points.keySet(), selection.ids());
        selection.click("a", false);
        assertEquals(points.keySet(), selection.ids(), "pressing a selected dot preserves the group for dragging");
        selection.click("b", true);
        assertEquals(Set.of("a", "c"), selection.ids());
        selection.begin(new Point(0, 0), false); selection.cancel();
        assertEquals(Set.of("a", "c"), selection.ids());
        selection.begin(new Point(1, 1), false); selection.finish(new Point(2, 2), points);
        assertTrue(selection.ids().isEmpty());
    }
}
