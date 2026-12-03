package org.atlasalign.plugin.analysis;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import javax.swing.*;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.export.SourcePixelReader.Bounds;

/** A temporary display selection; it never creates, edits or replaces an anatomical ROI. */
final class PreviewAreaPanel extends JPanel implements AutoCloseable {
    private final AnalysisViewport view = new AnalysisViewport();
    private final JPanel canvas;
    private final JLabel summary = new JLabel();
    private final JToggleButton pan = new JToggleButton("Pan");
    private final AnalysisJob job;
    private final Bounds centre;
    private Bounds selected, beforeDrag;
    private BufferedImage image;
    private SwingWorker<BufferedImage, Void> loader;
    private boolean closed, moving, drawing;
    private int lastX, lastY, firstX, firstY;

    PreviewAreaPanel(AnalysisJob job, Bounds initial) {
        super(new BorderLayout(5, 5)); this.job = job; selected = initial;
        centre = DetectionService.predictionBounds(job, true, null);
        setName("detectionPreviewAreaPanel");
        final var m = job.source().metadata(); view.bounds(new Bounds(0, 0, m.width(), m.height()));
        canvas = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics); updateSize();
                final Graphics2D g = (Graphics2D) graphics.create();
                g.setColor(Color.WHITE); g.drawString(image == null ? "Loading image…" : "Drag a rectangle for a test field · scroll to zoom", 12, 17);
                g.clip(view.area());
                if (image != null) g.drawImage(image, (int) Math.round(view.screenX(-.5)), (int) Math.round(view.screenY(-.5)),
                        (int) Math.ceil(m.width() * view.scale()), (int) Math.ceil(m.height() * view.scale()), null);
                if (selected != null) {
                    final int x = (int) Math.round(view.screenX(selected.minimumX() - .5));
                    final int y = (int) Math.round(view.screenY(selected.minimumY() - .5));
                    final int w = (int) Math.ceil(selected.width() * view.scale()), h = (int) Math.ceil(selected.height() * view.scale());
                    g.setColor(validSize() ? new Color(0, 220, 255, 45) : new Color(255, 180, 0, 65)); g.fillRect(x, y, w, h);
                    g.setColor(validSize() ? Color.CYAN : Color.ORANGE); g.setStroke(new BasicStroke(2)); g.drawRect(x, y, w, h);
                }
                g.dispose();
            }
        };
        canvas.setName("detectionPreviewAreaCanvas"); canvas.setPreferredSize(new Dimension(780, 480));
        canvas.setBackground(new Color(21, 25, 31)); canvas.setFocusable(true);
        final var mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                updateSize(); if (image == null || closed) return;
                canvas.requestFocusInWindow(); lastX = e.getX(); lastY = e.getY();
                moving = pan.isSelected() || SwingUtilities.isMiddleMouseButton(e);
                if (moving || !SwingUtilities.isLeftMouseButton(e) || !view.contains(e.getX(), e.getY())) return;
                beforeDrag = selected; firstX = pixelX(e.getX()); firstY = pixelY(e.getY()); drawing = true; describe();
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (moving) { view.pan(e.getX() - lastX, e.getY() - lastY); lastX = e.getX(); lastY = e.getY(); }
                else if (drawing) {
                    int x = pixelX(e.getX()), y = pixelY(e.getY());
                    selected = new Bounds(Math.min(firstX, x), Math.min(firstY, y), Math.abs(firstX - x) + 1, Math.abs(firstY - y) + 1);
                    describe();
                }
                canvas.repaint();
            }
            @Override public void mouseReleased(MouseEvent e) { moving = drawing = false; describe(); }
            @Override public void mouseWheelMoved(MouseWheelEvent e) {
                if (drawing || moving) return; updateSize(); view.zoom(Math.pow(1.2, -e.getPreciseWheelRotation()), e.getX(), e.getY()); canvas.repaint();
            }
        };
        canvas.addMouseListener(mouse); canvas.addMouseMotionListener(mouse); canvas.addMouseWheelListener(mouse);
        canvas.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancelRectangle");
        canvas.getActionMap().put("cancelRectangle", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { if (drawing) selected = beforeDrag; drawing = moving = false; describe(); canvas.repaint(); }
        });
        final JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        pan.setName("detectionPreviewPan"); pan.addActionListener(e -> cancelDrawing()); toolbar.add(pan);
        toolbar.add(action("−", "detectionPreviewZoomOut", () -> zoom(.8)));
        toolbar.add(action("Fit", "detectionPreviewFit", () -> { cancelDrawing(); view.fit(); canvas.repaint(); }));
        toolbar.add(action("+", "detectionPreviewZoomIn", () -> zoom(1.25)));
        toolbar.add(action("Reset to centre", "detectionPreviewReset", () -> { drawing = moving = false; selected = centre; describe(); canvas.repaint(); }));
        final JTextArea help = new JTextArea("Choose up to 256 × 256 original pixels. Zoom in for a smaller rectangle. This test field does not change your ROIs or the area used by Run selected ROIs.");
        help.setLineWrap(true); help.setWrapStyleWord(true); help.setEditable(false); help.setOpaque(false);
        final JPanel footer = new JPanel(new BorderLayout(0, 5)); footer.add(summary, BorderLayout.NORTH); footer.add(help);
        add(toolbar, BorderLayout.NORTH); add(canvas); add(footer, BorderLayout.SOUTH); describe();
    }
    void load(SourcePixelReader source) {
        loader = new SwingWorker<>() {
            @Override protected BufferedImage doInBackground() {
                if (!job.source().equals(source.snapshot())) throw new IllegalArgumentException("Source image changed; refresh Analysis Input.");
                final var shown = AnalysisPreview.read(source, job, this::isCancelled);
                if (!job.source().equals(source.snapshot())) throw new IllegalArgumentException("Source image changed while loading the view.");
                return shown;
            }
            @Override protected void done() {
                if (closed || isCancelled()) return;
                try { setImage(get()); } catch (Exception e) { summary.setText("Could not load this image. Cancel and refresh Analysis Input."); }
            }
        }; loader.execute();
    }
    void setImage(BufferedImage shown) { image = shown; describe(); canvas.repaint(); }
    boolean selectionReady() { return !closed && image != null && validSize() && !drawing; }
    Bounds selection() {
        if (image == null) throw new IllegalArgumentException("Wait for the image to load before choosing an area.");
        if (!validSize()) throw new IllegalArgumentException("Choose a smaller test field: at most 256 × 256 pixels. Zoom in to draw it more precisely.");
        return selected;
    }
    private boolean validSize() { return selected != null && selected.width() <= 256 && selected.height() <= 256; }
    private void updateSize() { view.size(canvas.getWidth(), canvas.getHeight()); }
    private int pixelX(double x) { return Math.max(0, Math.min(job.source().metadata().width() - 1, (int) Math.floor(view.sourceX(x) + .5))); }
    private int pixelY(double y) { return Math.max(0, Math.min(job.source().metadata().height() - 1, (int) Math.floor(view.sourceY(y) + .5))); }
    private void zoom(double factor) { if (drawing || moving) return; updateSize(); view.zoom(factor, canvas.getWidth() / 2.0, canvas.getHeight() / 2.0); canvas.repaint(); }
    private void describe() {
        summary.setText("Test field: " + selected.width() + " × " + selected.height() + " pixels at X " + selected.minimumX() + ", Y " + selected.minimumY() + (validSize() ? "" : " — too large; zoom in and select a smaller field"));
        firePropertyChange("selectionReady", null, selectionReady());
    }
    private void cancelDrawing() { if (drawing) selected = beforeDrag; drawing = moving = false; describe(); canvas.repaint(); }
    private JButton action(String label, String name, Runnable run) { final var b = new JButton(label); b.setName(name); b.addActionListener(e -> run.run()); return b; }
    @Override public void close() { closed = true; if (loader != null) loader.cancel(true); }
}
