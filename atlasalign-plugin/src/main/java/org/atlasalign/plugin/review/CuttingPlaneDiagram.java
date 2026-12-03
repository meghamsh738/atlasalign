package org.atlasalign.plugin.review;

import java.awt.*;
import javax.swing.JPanel;
import org.atlasalign.application.AtlasPlaneTilt;

/** Orientation cue only; the actual atlas is resliced by the existing verified plane sampler. */
final class CuttingPlaneDiagram extends JPanel {
    private AtlasPlaneTilt tilt = AtlasPlaneTilt.CORONAL;
    CuttingPlaneDiagram() { setPreferredSize(new Dimension(260, 110)); setName("cuttingPlaneDiagram"); }
    void setTilt(AtlasPlaneTilt value) { tilt = value; repaint(); }
    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        final Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            draw(g, 0, getWidth() / 2, "Left–right", "L", "R", tilt.sagittalDegrees());
            draw(g, getWidth() / 2, getWidth() - getWidth() / 2, "Top–bottom", "Top", "Bottom", tilt.horizontalDegrees());
            g.setColor(Color.DARK_GRAY); g.drawString("Atlas-plane orientation · schematic", 8, getHeight() - 5);
        } finally { g.dispose(); }
    }
    private void draw(Graphics2D g, int x, int width, String title, String first, String last, double angle) {
        final int centre = x + width / 2, y = 48, radius = Math.max(16, width / 2 - 20);
        g.setColor(Color.DARK_GRAY); g.drawString(title, x + 8, 14);
        g.setColor(new Color(225, 230, 235)); g.fillOval(centre - radius, y - 23, radius * 2, 46);
        g.setColor(Color.GRAY); g.drawLine(centre - radius, y, centre + radius, y);
        final int delta = (int) Math.round(Math.sin(Math.toRadians(angle)) * 26);
        g.setStroke(new BasicStroke(3f)); g.setColor(new Color(0, 119, 139));
        g.drawLine(centre - radius, y - delta, centre + radius, y + delta);
        g.setColor(Color.DARK_GRAY); g.drawString(first, centre - radius, 85);
        g.drawString(last, centre + radius - g.getFontMetrics().stringWidth(last), 85);
    }
}
