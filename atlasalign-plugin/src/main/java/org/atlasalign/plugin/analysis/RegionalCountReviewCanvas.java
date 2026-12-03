package org.atlasalign.plugin.analysis;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.application.roi.RoiPartOperation;

/** Original-pixel view of the section, HIP polygons and reviewed cell centres. */
final class RegionalCountReviewCanvas extends JPanel implements AutoCloseable {
    enum Tool { SELECT, ADD_CELL, EDIT_OUTLINE, PAN }

    interface Listener {
        void reviewChanged();
        void outlineChanged(List<AnalysisRoi> regions);
        void selectedCellChanged(String id);
        void problem(String message);
    }

    private record VertexHit(String regionId, int sourceSlice,
            String partId, String vertexId) { }
    private record EdgeHit(String regionId, int sourceSlice, String partId,
            String afterVertexId, double x, double y, double distance) { }

    private static final Color LEFT_OUTLINE = new Color(255, 194, 52);
    private static final Color RIGHT_OUTLINE = new Color(31, 217, 230);
    private static final Color ACCEPTED_CELL = new Color(141, 236, 122);
    private static final Color UNREVIEWED_CELL = new Color(31, 217, 230);
    private static final Color REJECTED_CELL = new Color(255, 104, 104);

    private final SourcePixelReader source;
    private final Listener listener;
    private final AnalysisViewport view = new AnalysisViewport();
    private AnalysisJob analysisJob;
    private List<AnalysisRoi> regions = List.of();
    private DetectionReview review;
    private Tool tool = Tool.SELECT;
    private int sourceSlice;
    private Bounds displayedBounds;
    private BufferedImage image;
    private SwingWorker<BufferedImage, Void> renderer;
    private AtomicBoolean rendererCancelled;
    private long renderGeneration;
    private boolean renderPending;
    private boolean paused;
    private boolean closed;
    private String selectedCellId;
    private long minimumFootprintSamples = 1;
    private VertexHit selectedVertex;
    private VertexHit draggingVertex;
    private String draggingCellId;
    private double dragX;
    private double dragY;
    private double cellStartX;
    private double cellStartY;
    private double cellPressX;
    private double cellPressY;
    private boolean panning;
    private int lastMouseX;
    private int lastMouseY;
    private boolean spaceDown;
    private List<Runnable> idleCallbacks = new ArrayList<>();

    RegionalCountReviewCanvas(final SourcePixelReader source,
            final Listener listener, final AnalysisJob job,
            final List<AnalysisRoi> regions,
            final DetectionReview review) {
        this.source = Objects.requireNonNull(source, "source");
        this.listener = Objects.requireNonNull(listener, "listener");
        setName("regionalCountReviewCanvas");
        setBackground(new Color(23, 27, 32));
        setPreferredSize(new Dimension(680, 450));
        setFocusable(true);
        setToolTipText("Original source pixels · scroll to zoom · hold Space or choose Pan to move");
        setData(job, regions, review, true);
        addMouseListeners();
        getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove-outline-vertex");
        getActionMap().put("remove-outline-vertex", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                removeSelectedVertex();
            }
        });
        getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), "remove-outline-vertex");
        getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel-edit-tool");
        getActionMap().put("cancel-edit-tool", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                cancelGesture();
                setTool(Tool.SELECT);
            }
        });
        getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0, true), "space-up");
        getActionMap().put("space-up", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                spaceDown = false;
            }
        });
        getInputMap(JComponent.WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "space-down");
        getActionMap().put("space-down", new AbstractAction() {
            @Override public void actionPerformed(final java.awt.event.ActionEvent event) {
                spaceDown = true;
            }
        });
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(
                    final java.awt.event.ComponentEvent event) {
                view.size(getWidth(), getHeight());
                requestImage();
            }
        });
    }

    void setData(final AnalysisJob updatedJob,
            final List<AnalysisRoi> updatedRegions,
            final DetectionReview updatedReview, final boolean fit) {
        analysisJob = Objects.requireNonNull(updatedJob, "job");
        regions = List.copyOf(updatedRegions);
        review = updatedReview;
        sourceSlice = updatedJob.selection().firstSlice();
        final Bounds nextBounds = boundsFor(updatedJob, regions);
        if (fit || displayedBounds == null || !displayedBounds.equals(nextBounds)) {
            view.bounds(nextBounds);
        }
        displayedBounds = nextBounds;
        image = null;
        requestImage();
        repaint();
    }

    void setReview(final DetectionReview updatedReview) {
        review = updatedReview;
        selectedCellId = null;
        repaint();
    }

    void setMinimumFootprintSamples(final long minimum) {
        if (minimum < 1) throw new IllegalArgumentException(
                "The minimum footprint must be at least one native sample.");
        minimumFootprintSamples = minimum;
        final DetectionReview.ObjectEdit selected = findCell(selectedCellId);
        if (selected != null && !RegionalCountDisplayFilter.includes(
                review, selected, minimumFootprintSamples)) {
            selectedCellId = null;
            listener.selectedCellChanged(null);
        }
        repaint();
    }

    void setTool(final Tool updated) {
        tool = Objects.requireNonNull(updated, "tool");
        cancelGesture();
        requestFocusInWindow();
        repaint();
    }

    Tool tool() { return tool; }
    String selectedCellId() { return selectedCellId; }
    AnalysisJob analysisJob() { return analysisJob; }
    List<AnalysisRoi> regions() { return regions; }

    List<DetectionReview.ObjectEdit> visibleObjects() {
        if (review == null) return List.of();
        return review.snapshot().objects().stream()
                .filter(object -> RegionalCountDisplayFilter.includes(review, object,
                        minimumFootprintSamples))
                .toList();
    }

    void selectCell(final String id) {
        selectedCellId = id;
        repaint();
    }

    void setSourceSlice(final int oneBasedSlice) {
        if (oneBasedSlice < analysisJob.selection().firstSlice()
                || oneBasedSlice > analysisJob.selection().lastSlice()) {
            throw new IllegalArgumentException("Choose a source slice inside the saved regional-count job.");
        }
        if (sourceSlice != oneBasedSlice) {
            sourceSlice = oneBasedSlice;
            selectedVertex = null;
            cancelGesture();
            requestImage();
            repaint();
        }
    }

    void fit() {
        view.fit();
        requestImage();
        repaint();
    }

    void zoom(final double factor) {
        view.size(getWidth(), getHeight());
        view.zoom(factor, getWidth() / 2.0, getHeight() / 2.0);
        requestImage();
        repaint();
    }

    void pauseAndWhenIdle(final Runnable action) {
        paused = true;
        if (rendererCancelled != null) rendererCancelled.set(true);
        afterRenderIdle(action);
    }

    void resume() {
        if (closed) return;
        paused = false;
        requestImage();
    }

    void closeWhenIdle(final Runnable action) {
        closed = true;
        paused = true;
        if (rendererCancelled != null) rendererCancelled.set(true);
        afterRenderIdle(action);
    }

    private void afterRenderIdle(final Runnable action) {
        if (renderer == null) {
            SwingUtilities.invokeLater(action);
        } else {
            idleCallbacks.add(action);
        }
    }

    @Override public void close() {
        closed = true;
        paused = true;
        if (rendererCancelled != null) rendererCancelled.set(true);
    }

    @Override protected void paintComponent(final Graphics graphics) {
        super.paintComponent(graphics);
        view.size(getWidth(), getHeight());
        final Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON);
        final Rectangle area = view.area();
        g.setColor(getBackground());
        g.fillRect(area.x, area.y, area.width, area.height);
        g.clip(area);
        if (image != null && displayedBounds != null) {
            final int x = (int) Math.round(view.screenX(
                    displayedBounds.minimumX() - .5));
            final int y = (int) Math.round(view.screenY(
                    displayedBounds.minimumY() - .5));
            final int width = Math.max(1, (int) Math.ceil(
                    displayedBounds.width() * view.scale()));
            final int height = Math.max(1, (int) Math.ceil(
                    displayedBounds.height() * view.scale()));
            g.drawImage(image, x, y, width, height, null);
        } else {
            g.setColor(Color.WHITE);
            g.drawString(closed ? "Review closed"
                    : "Loading original section pixels…", area.x + 12, area.y + 20);
        }
        drawOutlines(g);
        drawCells(g);
        g.setClip(null);
        g.setColor(new Color(235, 238, 242));
        g.drawString("Original source pixels · C"
                        + analysisJob.selection().channels().get(0).sourceChannel()
                        + " · Z " + sourceSlice,
                12, 17);
        g.dispose();
    }

    private void drawOutlines(final Graphics2D g) {
        final BasicStroke solid = new BasicStroke(2.1f,
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        final BasicStroke dashed = new BasicStroke(1.8f,
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f,
                new float[]{6f, 5f}, 0f);
        for (final AnalysisRoi region : regions) {
            final Color color = outlineColor(region);
            final List<AnalysisRoi.Part> parts = region.perSliceOutlines()
                    .getOrDefault(sourceSlice, region.outline());
            for (final AnalysisRoi.Part part : parts) {
                drawPart(g, part, color,
                        part.operation() == RoiPartOperation.SUBTRACT
                                ? dashed : solid, region.id(), true);
            }
            for (final AnalysisRoi.Part part : region.exclusions()) {
                drawPart(g, part, color, dashed, region.id(), false);
            }
        }
    }

    private void drawPart(final Graphics2D g, final AnalysisRoi.Part part,
            final Color color, final BasicStroke stroke, final String regionId,
            final boolean editable) {
        if (part.vertices().size() < 3) return;
        final Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < part.vertices().size(); i++) {
            final AnalysisRoi.Vertex vertex = part.vertices().get(i);
            final double x = view.screenX(vertex.x());
            final double y = view.screenY(vertex.y());
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.closePath();
        g.setColor(color);
        g.setStroke(stroke);
        g.draw(path);
        if (editable && tool == Tool.EDIT_OUTLINE) {
            for (final AnalysisRoi.Vertex vertex : part.vertices()) {
                final double sx = view.screenX(vertex.x());
                final double sy = view.screenY(vertex.y());
                final boolean selected = selectedVertex != null
                        && selectedVertex.regionId().equals(regionId)
                        && selectedVertex.partId().equals(part.id())
                        && selectedVertex.vertexId().equals(vertex.id());
                final int radius = selected ? 8 : 5;
                g.setColor(selected ? Color.WHITE : color);
                g.fillOval((int) Math.round(sx) - radius,
                        (int) Math.round(sy) - radius, radius * 2, radius * 2);
                g.setColor(new Color(18, 22, 26));
                g.setStroke(new BasicStroke(1.2f));
                g.drawOval((int) Math.round(sx) - radius,
                        (int) Math.round(sy) - radius, radius * 2, radius * 2);
            }
        }
    }

    private void drawCells(final Graphics2D g) {
        if (review == null) return;
        final double z = sourceSlice - 1.0;
        for (final DetectionReview.ObjectEdit object : visibleObjects()) {
            if (Math.abs(object.z() - z) > .51) continue;
            final double sx = view.screenX(object.x());
            final double sy = view.screenY(object.y());
            if (object.id().equals(selectedCellId)) {
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(1.7f));
                g.drawOval((int) Math.round(sx) - 8,
                        (int) Math.round(sy) - 8, 16, 16);
            }
            if (object.decision() == DetectionReview.Decision.REJECTED) {
                g.setColor(REJECTED_CELL);
                g.setStroke(new BasicStroke(2.2f));
                g.drawLine((int) Math.round(sx) - 4,
                        (int) Math.round(sy) - 4, (int) Math.round(sx) + 4,
                        (int) Math.round(sy) + 4);
                g.drawLine((int) Math.round(sx) - 4,
                        (int) Math.round(sy) + 4, (int) Math.round(sx) + 4,
                        (int) Math.round(sy) - 4);
                continue;
            }
            g.setColor(object.decision() == DetectionReview.Decision.ACCEPTED
                    ? ACCEPTED_CELL : UNREVIEWED_CELL);
            final int radius = object.id().equals(draggingCellId) ? 7 : 5;
            final double x = object.id().equals(draggingCellId) ? dragX : sx;
            final double y = object.id().equals(draggingCellId) ? dragY : sy;
            g.fillOval((int) Math.round(x) - radius,
                    (int) Math.round(y) - radius, radius * 2, radius * 2);
        }
    }

    private Color outlineColor(final AnalysisRoi region) {
        // The job's visible-side mapping is supplied separately by the panel.
        return region.side() == org.atlasalign.application.roi.ReviewerRoiSide.RIGHT
                ? RIGHT_OUTLINE : LEFT_OUTLINE;
    }

    private void addMouseListeners() {
        final MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(final MouseEvent event) {
                if (closed || paused) return;
                updateViewSize();
                requestFocusInWindow();
                lastMouseX = event.getX();
                lastMouseY = event.getY();
                panning = tool == Tool.PAN || spaceDown
                        || SwingUtilities.isMiddleMouseButton(event);
                if (panning || !SwingUtilities.isLeftMouseButton(event)
                        || !view.contains(event.getX(), event.getY())) return;
                final double[] point = sourcePoint(event);
                if (tool == Tool.EDIT_OUTLINE) {
                    final VertexHit hit = nearestVertex(event.getX(), event.getY());
                    if (hit != null) {
                        selectedVertex = hit;
                        draggingVertex = hit;
                        repaint();
                        return;
                    }
                    selectedVertex = null;
                    repaint();
                    return;
                }
                if (tool == Tool.ADD_CELL) {
                    if (review == null) {
                        listener.problem("Run the current HIP regions before adding cells.");
                        return;
                    }
                    try {
                        selectedCellId = review.add(point[0], point[1],
                                sourceSlice - 1.0);
                        listener.reviewChanged();
                        listener.selectedCellChanged(selectedCellId);
                        repaint();
                    } catch (RuntimeException error) {
                        listener.problem(error.getMessage());
                    }
                    return;
                }
                selectNearestCell(point[0], point[1]);
                if (selectedCellId != null) {
                    final DetectionReview.ObjectEdit object = findCell(selectedCellId);
                    if (object != null) {
                        draggingCellId = selectedCellId;
                        cellPressX = point[0];
                        cellPressY = point[1];
                        cellStartX = object.x();
                        cellStartY = object.y();
                        dragX = event.getX();
                        dragY = event.getY();
                    }
                }
            }

            @Override public void mouseDragged(final MouseEvent event) {
                if (panning) {
                    view.pan(event.getX() - lastMouseX,
                            event.getY() - lastMouseY);
                    lastMouseX = event.getX();
                    lastMouseY = event.getY();
                    requestImage();
                    repaint();
                } else if (draggingVertex != null) {
                    final double[] point = sourcePoint(event);
                    try {
                        regions = RegionalCountOutlineEditor.moveVertex(regions,
                                draggingVertex.regionId(), draggingVertex.sourceSlice(),
                                draggingVertex.partId(), draggingVertex.vertexId(),
                                point[0], point[1],
                                analysisJob.source().metadata().width(),
                                analysisJob.source().metadata().height());
                        listener.outlineChanged(regions);
                        expandViewIfNeeded();
                        repaint();
                    } catch (RuntimeException error) {
                        listener.problem(error.getMessage());
                    }
                } else if (draggingCellId != null) {
                    dragX = event.getX();
                    dragY = event.getY();
                    repaint();
                }
            }

            @Override public void mouseReleased(final MouseEvent event) {
                if (panning) {
                    panning = false;
                    return;
                }
                if (draggingVertex != null) {
                    draggingVertex = null;
                    return;
                }
                if (draggingCellId != null) {
                    final String id = draggingCellId;
                    draggingCellId = null;
                    final double[] point = sourcePoint(event);
                    try {
                        review.move(id, point[0], point[1], sourceSlice - 1.0);
                        listener.reviewChanged();
                    } catch (RuntimeException error) {
                        listener.problem(error.getMessage());
                    }
                    repaint();
                }
            }

            @Override public void mouseClicked(final MouseEvent event) {
                if (closed || paused || tool != Tool.EDIT_OUTLINE
                        || !SwingUtilities.isLeftMouseButton(event)
                        || event.getClickCount() != 2
                        || !view.contains(event.getX(), event.getY())) return;
                final EdgeHit edge = nearestEdge(event.getX(), event.getY());
                if (edge == null) return;
                try {
                    regions = RegionalCountOutlineEditor.insertVertex(regions,
                            edge.regionId(), edge.sourceSlice(), edge.partId(),
                            edge.afterVertexId(), edge.x(), edge.y(),
                            analysisJob.source().metadata().width(),
                            analysisJob.source().metadata().height());
                    final AnalysisRoi.Part part = findPart(
                            edge.regionId(), edge.sourceSlice(), edge.partId());
                    selectedVertex = new VertexHit(edge.regionId(),
                            edge.sourceSlice(), edge.partId(),
                            part.vertices().get(indexAfter(part, edge.afterVertexId())).id());
                    listener.outlineChanged(regions);
                    repaint();
                } catch (RuntimeException error) {
                    listener.problem(error.getMessage());
                }
            }

            @Override public void mouseWheelMoved(final MouseWheelEvent event) {
                if (panning || closed || paused) return;
                updateViewSize();
                view.zoom(Math.pow(1.2, -event.getPreciseWheelRotation()),
                        event.getX(), event.getY());
                requestImage();
                repaint();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    private void selectNearestCell(final double x, final double y) {
        final DetectionReview.Snapshot snapshot = review == null
                ? null : review.snapshot();
        if (snapshot == null) {
            selectedCellId = null;
            listener.selectedCellChanged(null);
            return;
        }
        final double maxDistance = 12.0 / Math.max(.0001, view.scale());
        DetectionReview.ObjectEdit nearest = null;
        double distance = maxDistance;
        for (final DetectionReview.ObjectEdit object : snapshot.objects()) {
            if (Math.abs(object.z() - (sourceSlice - 1.0)) > .51) continue;
            final double next = Math.hypot(object.x() - x, object.y() - y);
            if (next < distance) {
                distance = next;
                nearest = object;
            }
        }
        selectedCellId = nearest == null ? null : nearest.id();
        listener.selectedCellChanged(selectedCellId);
        repaint();
    }

    private DetectionReview.ObjectEdit findCell(final String id) {
        if (review == null || id == null) return null;
        return review.snapshot().objects().stream()
                .filter(object -> object.id().equals(id)).findFirst().orElse(null);
    }

    private VertexHit nearestVertex(final double x, final double y) {
        VertexHit nearest = null;
        double distance = 11.0;
        for (final AnalysisRoi region : regions) {
            for (final AnalysisRoi.Part part : currentParts(region)) {
                for (final AnalysisRoi.Vertex vertex : part.vertices()) {
                    final double next = Math.hypot(view.screenX(vertex.x()) - x,
                            view.screenY(vertex.y()) - y);
                    if (next < distance) {
                        distance = next;
                        nearest = new VertexHit(region.id(), sourceSlice,
                                part.id(), vertex.id());
                    }
                }
            }
        }
        return nearest;
    }

    private EdgeHit nearestEdge(final double x, final double y) {
        EdgeHit nearest = null;
        double bestDistance = 10.0;
        for (final AnalysisRoi region : regions) {
            for (final AnalysisRoi.Part part : currentParts(region)) {
                final List<AnalysisRoi.Vertex> vertices = part.vertices();
                for (int i = 0; i < vertices.size(); i++) {
                    final AnalysisRoi.Vertex a = vertices.get(i);
                    final AnalysisRoi.Vertex b = vertices.get((i + 1) % vertices.size());
                    final double ax = view.screenX(a.x()), ay = view.screenY(a.y());
                    final double bx = view.screenX(b.x()), by = view.screenY(b.y());
                    final double dx = bx - ax, dy = by - ay;
                    final double lengthSquared = dx * dx + dy * dy;
                    final double t = lengthSquared == 0 ? 0
                            : Math.max(0, Math.min(1,
                                    ((x - ax) * dx + (y - ay) * dy) / lengthSquared));
                    final double px = ax + t * dx, py = ay + t * dy;
                    final double distance = Math.hypot(px - x, py - y);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        nearest = new EdgeHit(region.id(), sourceSlice,
                                part.id(), a.id(),
                                a.x() + t * (b.x() - a.x()),
                                a.y() + t * (b.y() - a.y()), distance);
                    }
                }
            }
        }
        return nearest;
    }

    private List<AnalysisRoi.Part> currentParts(final AnalysisRoi region) {
        final List<AnalysisRoi.Part> visible = new ArrayList<>(region.perSliceOutlines()
                .getOrDefault(sourceSlice, region.outline()));
        visible.addAll(region.exclusions());
        return visible;
    }

    private AnalysisRoi.Part findPart(final String regionId,
            final int selectedSlice, final String partId) {
        final AnalysisRoi region = regions.stream()
                .filter(value -> value.id().equals(regionId)).findFirst().orElseThrow();
        return currentParts(region).stream().filter(part -> part.id().equals(partId))
                .findFirst().orElseThrow();
    }

    private static int indexAfter(final AnalysisRoi.Part part,
            final String vertexId) {
        for (int i = 0; i < part.vertices().size(); i++) {
            if (part.vertices().get(i).id().equals(vertexId)) {
                return (i + 1) % part.vertices().size();
            }
        }
        return 0;
    }

    private void removeSelectedVertex() {
        if (tool != Tool.EDIT_OUTLINE || selectedVertex == null || closed) return;
        try {
            regions = RegionalCountOutlineEditor.removeVertex(regions,
                    selectedVertex.regionId(), selectedVertex.sourceSlice(),
                    selectedVertex.partId(), selectedVertex.vertexId());
            selectedVertex = null;
            listener.outlineChanged(regions);
            repaint();
        } catch (RuntimeException error) {
            listener.problem(error.getMessage());
        }
    }

    private void cancelGesture() {
        panning = false;
        draggingVertex = null;
        draggingCellId = null;
        repaint();
    }

    private void updateViewSize() {
        view.size(getWidth(), getHeight());
    }

    private double[] sourcePoint(final MouseEvent event) {
        final var metadata = analysisJob.source().metadata();
        final double x = Math.max(0, Math.min(metadata.width() - 1,
                view.sourceX(event.getX())));
        final double y = Math.max(0, Math.min(metadata.height() - 1,
                view.sourceY(event.getY())));
        return new double[]{x, y};
    }

    private void expandViewIfNeeded() {
        final Bounds next = boundsFor(analysisJob, regions);
        if (!next.equals(displayedBounds)
                && (next.minimumX() < displayedBounds.minimumX()
                    || next.minimumY() < displayedBounds.minimumY()
                    || next.maximumXExclusive() > displayedBounds.maximumXExclusive()
                    || next.maximumYExclusive() > displayedBounds.maximumYExclusive())) {
            displayedBounds = next;
            view.bounds(next);
            requestImage();
        }
    }

    private void requestImage() {
        if (closed || paused || analysisJob == null) return;
        renderGeneration++;
        if (renderer != null) {
            renderPending = true;
            if (rendererCancelled != null) rendererCancelled.set(true);
            return;
        }
        updateViewSize();
        final Bounds visible = view.visible();
        final int width = Math.max(1, view.area().width);
        final int height = Math.max(1, view.area().height);
        final int channel = analysisJob.selection().channels().get(0).sourceChannel();
        final int frame = analysisJob.selection().frame();
        final long generation = renderGeneration;
        final AtomicBoolean cancel = new AtomicBoolean();
        rendererCancelled = cancel;
        renderer = new SwingWorker<>() {
            @Override protected BufferedImage doInBackground() throws Exception {
                final var expected = analysisJob.source();
                if (!expected.equals(source.snapshot())) {
                    throw new IllegalStateException("The opened source changed. Reopen the section before continuing.");
                }
                final BufferedImage shown = renderVisible(source,
                        channel, sourceSlice, frame, visible, width, height,
                        cancel::get);
                if (!expected.equals(source.snapshot())) {
                    throw new IllegalStateException("The opened source changed while its pixels were being displayed.");
                }
                return shown;
            }

            @Override protected void done() {
                final SwingWorker<BufferedImage, Void> completed = this;
                if (renderer == completed) {
                    renderer = null;
                    rendererCancelled = null;
                }
                if (!closed && !cancel.get() && generation == renderGeneration) {
                    try {
                        image = get();
                        displayedBounds = visible;
                    } catch (Exception error) {
                        image = null;
                        listener.problem(message(error));
                    }
                    repaint();
                }
                final List<Runnable> callbacks = idleCallbacks;
                idleCallbacks = new ArrayList<>();
                callbacks.forEach(Runnable::run);
                if (renderPending) {
                    renderPending = false;
                    requestImage();
                }
            }
        };
        renderer.execute();
    }

    static BufferedImage renderVisible(final SourcePixelReader source,
            final int channel, final int slice, final int frame,
            final Bounds visible, final int requestedWidth,
            final int requestedHeight, final BooleanSupplier cancelled) {
        final int width = Math.max(1,
                Math.min(visible.width(), requestedWidth));
        final int height = Math.max(1,
                Math.min(visible.height(), requestedHeight));
        final double[] values = new double[Math.multiplyExact(width, height)];
        double minimum = Double.POSITIVE_INFINITY;
        double maximum = Double.NEGATIVE_INFINITY;
        // Read adjacent native rows together so compressed slide tiles are decoded once per strip.
        // The caller verifies the entire source before and after this display read.
        final int rowsPerStrip = Math.max(1, (1024 * 1024) / visible.width());
        int stripStart = visible.minimumY();
        int stripEnd = stripStart;
        Object pixels = null;
        for (int y = 0; y < height; y++) {
            check(cancelled);
            final int sourceY = visible.minimumY() + (int) ((long) y * visible.height() / height);
            if (sourceY >= stripEnd) {
                stripStart = sourceY;
                int rows = Math.min(rowsPerStrip, visible.maximumYExclusive() - sourceY);
                stripEnd = sourceY + rows;
                final SourcePixelReader.PixelBlock block = source.readPlane(channel, slice, frame,
                        new Bounds(visible.minimumX(), sourceY, visible.width(), rows));
                if (block.width() != visible.width() || block.height() != rows) {
                    throw new IllegalStateException("The source reader returned an unexpected native pixel block.");
                }
                pixels = block instanceof SourcePixelReader.ByteBlock bytes ? bytes.pixels()
                        : block instanceof SourcePixelReader.UnsignedShortBlock shorts ? shorts.pixels()
                        : ((SourcePixelReader.FloatBlock) block).pixels();
            }
            final int rowOffset = (sourceY - stripStart) * visible.width();
            for (int x = 0; x < width; x++) {
                final int sourceX = Math.min(visible.width() - 1,
                        (int) ((long) x * visible.width() / width));
                final double value = pixels instanceof byte[] bytes
                        ? bytes[rowOffset + sourceX] & 255
                        : pixels instanceof short[] shorts
                                ? shorts[rowOffset + sourceX] & 65535
                                : ((float[]) pixels)[rowOffset + sourceX];
                values[y * width + x] = value;
                if (Double.isFinite(value)) {
                    minimum = Math.min(minimum, value);
                    maximum = Math.max(maximum, value);
                }
            }
        }
        final BufferedImage shown = new BufferedImage(width, height,
                BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < values.length; i++) {
            check(cancelled);
            final double value = values[i];
            final int grey = !Double.isFinite(value) || maximum <= minimum ? 0
                    : Math.max(0, Math.min(255,
                            (int) Math.round(255 * (value - minimum)
                                    / (maximum - minimum))));
            shown.setRGB(i % width, i / width,
                    (grey << 16) | (grey << 8) | grey);
        }
        return shown;
    }

    private static Bounds boundsFor(final AnalysisJob job,
            final List<AnalysisRoi> regions) {
        final int width = job.source().metadata().width();
        final int height = job.source().metadata().height();
        double minX = Double.POSITIVE_INFINITY, minY = minX;
        double maxX = Double.NEGATIVE_INFINITY, maxY = maxX;
        for (final AnalysisRoi region : regions) {
            final List<AnalysisRoi.Part> parts = new ArrayList<>(region.outline());
            region.perSliceOutlines().values().forEach(parts::addAll);
            parts.addAll(region.exclusions());
            for (final AnalysisRoi.Part part : parts) {
                for (final AnalysisRoi.Vertex vertex : part.vertices()) {
                    minX = Math.min(minX, vertex.x());
                    minY = Math.min(minY, vertex.y());
                    maxX = Math.max(maxX, vertex.x());
                    maxY = Math.max(maxY, vertex.y());
                }
            }
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY)) {
            return new Bounds(0, 0, width, height);
        }
        final int x = (int) Math.max(0, Math.floor(minX) - 16);
        final int y = (int) Math.max(0, Math.floor(minY) - 16);
        final int endX = (int) Math.min(width, Math.ceil(maxX) + 17);
        final int endY = (int) Math.min(height, Math.ceil(maxY) + 17);
        if (endX <= x || endY <= y) {
            throw new IllegalArgumentException("Regional outlines do not intersect the source image.");
        }
        return new Bounds(x, y, endX - x, endY - y);
    }

    private static void check(final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Regional count image render cancelled.");
        }
    }

    private static String message(final Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage() == null ? root.getClass().getSimpleName()
                : root.getMessage();
    }
}
