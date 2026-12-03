package org.atlasalign.plugin.review;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.atlasalign.core.Point2D;

/** Screen-space selection only; it never changes a point or a review revision. */
final class DotSelection {
    private final Set<String> ids = new LinkedHashSet<>();
    private Point start;
    private Point end;
    private boolean additive;

    Set<String> ids() { return Set.copyOf(ids); }
    boolean contains(String id) { return ids.contains(id); }
    boolean dragging() { return start != null; }
    static boolean additive(MouseEvent e) { return e.isShiftDown() || e.isControlDown() || e.isMetaDown(); }

    void click(String id, boolean toggle) {
        if (!toggle && !ids.contains(id)) ids.clear();
        if (!toggle || !ids.remove(id)) ids.add(id);
    }

    void begin(Point point, boolean add) { start = point; end = point; additive = add; }
    void drag(Point point) { if (start != null) end = point; }
    void finish(Point point, Map<String, Point2D> screenPoints) {
        if (start == null) return;
        end = point;
        final Rectangle2D box = rectangle();
        if (!additive) ids.clear();
        screenPoints.forEach((id, p) -> {
            if (p.x() >= box.getMinX() && p.x() <= box.getMaxX()
                    && p.y() >= box.getMinY() && p.y() <= box.getMaxY()) ids.add(id);
        });
        cancel();
    }
    void retain(Set<String> available) { ids.retainAll(available); }
    void clear() { ids.clear(); cancel(); }
    void cancel() { start = null; end = null; }
    private Rectangle2D rectangle() {
        return new Rectangle2D.Double(Math.min(start.x, end.x), Math.min(start.y, end.y),
                Math.abs(end.x - start.x), Math.abs(end.y - start.y));
    }
    void paint(Graphics2D g) {
        if (start == null) return;
        final var copy = (Graphics2D) g.create();
        copy.setColor(new Color(80, 190, 255, 35)); copy.fill(rectangle());
        copy.setColor(new Color(120, 215, 255));
        copy.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                10, new float[]{5, 4}, 0));
        copy.draw(rectangle()); copy.dispose();
    }
}
