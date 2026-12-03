package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.swing.JPanel;

/** Read-only source-plane preview with editable, source-coordinate cell overlays. */
final class CellsCanvas extends JPanel {
    enum Tool { SELECT, ADD, PAINT, ERASE }
    interface Listener {
        void selected(int id);
        void addMissing(double x, double y, int z);
        void paintBody(int id, double x, double y, int z, boolean erase);
    }

    private ImagePlus source;
    private BufferedImage preview;
    private List<CellsEngine.Candidate> candidates = List.of();
    private Map<Integer, CellsWorkflow.Edit> edits = Map.of();
    private Set<Integer> reviewerAddedIds = Set.of();
    private int firstZ = 1;
    private int displayedZ = 1;
    private int selectedId = -1;
    private Tool tool = Tool.SELECT;
    private Point zoomCentre;
    private Listener listener = new Listener() {
        public void selected(final int id) { }
        public void addMissing(final double x, final double y, final int z) { }
        public void paintBody(final int id, final double x, final double y, final int z, final boolean erase) { }
    };

    CellsCanvas() {
        setName("cellsImageCanvas");
        setOpaque(true);
        setBackground(new Color(22, 28, 31));
        setPreferredSize(new Dimension(560, 420));
        setMinimumSize(new Dimension(260, 200));
        final MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(final MouseEvent event) {
                if (event.getClickCount() == 2 && tool == Tool.SELECT && source != null) {
                    zoomCentre = zoomCentre == null ? toSource(event.getPoint()) : null;
                    repaint();
                } else {
                    interact(event);
                }
            }
            @Override public void mouseDragged(final MouseEvent event) { paint(event); }
        };
        setToolTipText("Scroll to change depth. In Select mode, double-click the image to magnify a cell or return to the whole field.");
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void setListener(final Listener listener) { this.listener = Objects.requireNonNull(listener); }
    void setSource(final ImagePlus source) {
        if (this.source != source) zoomCentre = null;
        this.source = source;
        repaint();
    }
    void setScene(final BufferedImage preview, final int displayedZ, final int firstZ,
            final List<CellsEngine.Candidate> candidates,
            final Map<Integer, CellsWorkflow.Edit> edits, final int selectedId) {
        setScene(preview, displayedZ, firstZ, candidates, edits, selectedId, Set.of());
    }
    void setScene(final BufferedImage preview, final int displayedZ, final int firstZ,
            final List<CellsEngine.Candidate> candidates,
            final Map<Integer, CellsWorkflow.Edit> edits, final int selectedId,
            final Set<Integer> reviewerAddedIds) {
        this.preview = preview;
        this.displayedZ = displayedZ;
        this.firstZ = firstZ;
        this.candidates = List.copyOf(candidates);
        this.edits = Map.copyOf(edits);
        this.reviewerAddedIds = Set.copyOf(reviewerAddedIds);
        this.selectedId = selectedId;
        repaint();
    }
    void setTool(final Tool tool) { this.tool = Objects.requireNonNull(tool); setCursor(tool == Tool.SELECT ? java.awt.Cursor.getDefaultCursor() : java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR)); }

    @Override protected void paintComponent(final Graphics graphics) {
        super.paintComponent(graphics);
        if (preview == null || source == null) {
            final Graphics2D g = (Graphics2D) graphics.create();
            g.setColor(new Color(226, 232, 235));
            g.drawString("Choose an open image to preview", 18, 30);
            g.dispose();
            return;
        }
        final Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        final Viewport viewport = viewport();
        g.drawImage(preview, viewport.x(), viewport.y(), viewport.width(), viewport.height(), null);
        final int sourceWidth = source.getWidth();
        final int sourceHeight = source.getHeight();
        final double scaleX = viewport.width() / (double) sourceWidth;
        final double scaleY = viewport.height() / (double) sourceHeight;
        for (final CellsEngine.Candidate candidate : candidates) {
            final CellsWorkflow.Edit edit = edits.get(candidate.id());
            if (edit == null || !edit.skipBody()) drawBody(g, candidate, edit, viewport, scaleX, scaleY, sourceWidth, sourceHeight);
            if ((int) Math.round(candidate.centreZ()) != displayedZ) continue;
            final int x = viewport.x() + (int) Math.round((candidate.x() + .5) * scaleX);
            final int y = viewport.y() + (int) Math.round((candidate.y() + .5) * scaleY);
            final Color color = color(candidate, edit, reviewerAddedIds.contains(candidate.id()));
            g.setColor(color);
            final int radius = candidate.id() == selectedId ? 9 : 7;
            g.setStroke(new BasicStroke(candidate.id() == selectedId ? 2.5f : 1.7f));
            g.drawOval(x - radius, y - radius, radius * 2, radius * 2);
            final String tag = Integer.toString(candidate.id());
            final FontMetrics fm = g.getFontMetrics();
            final int labelWidth = fm.stringWidth(tag) + 8;
            g.fillRoundRect(x + 10, y - fm.getAscent() - 3, labelWidth, fm.getHeight() + 2, 6, 6);
            g.setColor(new Color(12, 18, 20));
            g.drawString(tag, x + 14, y - 3);
        }
        g.setColor(new Color(235, 242, 245));
        g.drawString("Z " + displayedZ + " · " + candidates.size() + " candidates", 12, 20);
        g.dispose();
    }

    private void drawBody(final Graphics2D g, final CellsEngine.Candidate candidate,
            final CellsWorkflow.Edit edit, final Viewport viewport, final double scaleX,
            final double scaleY, final int width, final int height) {
        final int[] voxels = edit != null && edit.body() != null ? edit.body() : candidate.voxels();
        if (voxels.length == 0) return;
        final long planeAreaLong = (long) width * height;
        if (planeAreaLong <= 0 || planeAreaLong > Integer.MAX_VALUE) return;
        final int planeArea = (int) planeAreaLong;
        g.setColor(candidate.id() == selectedId ? new Color(50, 222, 194, 115) : new Color(105, 204, 185, 70));
        for (final int voxel : voxels) {
            if (voxel < 0) continue;
            final int zOffset = voxel / planeArea;
            final int z = firstZ + zOffset;
            if (z != displayedZ) continue;
            final int xy = voxel % planeArea;
            final int x = xy % width, y = xy / width;
            if (x >= width || y >= height) continue;
            final int sx = viewport.x() + (int) Math.round(x * scaleX);
            final int sy = viewport.y() + (int) Math.round(y * scaleY);
            g.fillRect(sx, sy, Math.max(1, (int) Math.ceil(scaleX)), Math.max(1, (int) Math.ceil(scaleY)));
        }
    }

    private void interact(final MouseEvent event) {
        if (source == null || preview == null) return;
        final Point pixel = toSource(event.getPoint());
        if (pixel == null) return;
        if (tool == Tool.ADD) { listener.addMissing(pixel.x, pixel.y, displayedZ); return; }
        if (tool == Tool.PAINT || tool == Tool.ERASE) {
            if (selectedId > 0) listener.paintBody(selectedId, pixel.x, pixel.y, displayedZ, tool == Tool.ERASE);
            return;
        }
        final CellsEngine.Candidate nearest = candidates.stream()
                .filter(c -> (int) Math.round(c.centreZ()) == displayedZ)
                .min((a, b) -> Double.compare(distance(a, pixel), distance(b, pixel)))
                .filter(c -> distance(c, pixel) <= 24 / Math.max(.1, viewport().width() / (double) source.getWidth()))
                .orElse(null);
        if (nearest != null) listener.selected(nearest.id());
    }

    private void paint(final MouseEvent event) {
        if (source == null || preview == null || selectedId <= 0 || (tool != Tool.PAINT && tool != Tool.ERASE)) return;
        final Point pixel = toSource(event.getPoint());
        if (pixel != null) listener.paintBody(selectedId, pixel.x, pixel.y, displayedZ, tool == Tool.ERASE);
    }

    private static double distance(final CellsEngine.Candidate candidate, final Point point) {
        final double dx = candidate.x() - point.x;
        final double dy = candidate.y() - point.y;
        return Math.sqrt(dx * dx + dy * dy);
    }

    private Point toSource(final Point point) {
        final Viewport viewport = viewport();
        if (point.x < viewport.x() || point.y < viewport.y() || point.x >= viewport.x() + viewport.width() || point.y >= viewport.y() + viewport.height()) return null;
        return new Point(
                Math.max(0, Math.min(source.getWidth() - 1, (int) ((point.x - viewport.x()) * (double) source.getWidth() / viewport.width()))),
                Math.max(0, Math.min(source.getHeight() - 1, (int) ((point.y - viewport.y()) * (double) source.getHeight() / viewport.height()))));
    }

    private Viewport viewport() {
        if (source == null) return new Viewport(0, 0, getWidth(), getHeight());
        final int w = source.getWidth(), h = source.getHeight();
        final double fit = Math.min((getWidth() - 24.0) / w, (getHeight() - 32.0) / h);
        final double scale = zoomCentre == null ? fit : Math.max(2.0, fit * 3);
        final int dw = Math.max(1, (int) Math.floor(w * Math.max(0.01, scale)));
        final int dh = Math.max(1, (int) Math.floor(h * Math.max(0.01, scale)));
        if (zoomCentre != null) {
            return new Viewport(getWidth() / 2 - (int) Math.round((zoomCentre.x + .5) * scale),
                    getHeight() / 2 - (int) Math.round((zoomCentre.y + .5) * scale), dw, dh);
        }
        return new Viewport((getWidth() - dw) / 2, (getHeight() - dh) / 2, dw, dh);
    }

    private static Color color(final CellsEngine.Candidate candidate,
            final CellsWorkflow.Edit edit, final boolean reviewerAdded) {
        if (reviewerAdded) return new Color(190, 143, 255);
        if (edit != null && edit.decision() != CellsWorkflow.Decision.AUTO) {
            return switch (edit.decision()) {
                case CELL -> new Color(55, 227, 184);
                case REJECT -> new Color(236, 98, 97);
                case UNSURE -> new Color(248, 187, 72);
                case AUTO -> new Color(77, 201, 230);
            };
        }
        if (candidate.clipped()) return new Color(244, 177, 64);
        return switch (candidate.status()) {
            case COUNTED -> new Color(55, 227, 184);
            case REVIEW -> new Color(248, 187, 72);
            case REJECTED -> new Color(236, 98, 97);
            case UNMARKED -> new Color(77, 201, 230);
        };
    }

    private record Viewport(int x, int y, int width, int height) { }
}
