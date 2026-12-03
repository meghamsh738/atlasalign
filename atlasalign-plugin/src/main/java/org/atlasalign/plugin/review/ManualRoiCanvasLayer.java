package org.atlasalign.plugin.review;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.atlasalign.application.roi.ReviewerRoi;
import org.atlasalign.application.roi.ReviewerRoiPart;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.application.roi.ReviewerRoiVertex;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;

/** Display-only rendering and gestures for exact source-coordinate ROIs. */
final class ManualRoiCanvasLayer {

    enum CaptureMode {
        POLYGON,
        FREEHAND
    }

    interface Listener {
        Listener NOOP = new Listener() { };

        default void select(final String roiId) { }

        default void addVertex(final Point2D sourcePoint) { }

        default void addFreehandVertices(
                final List<Point2D> sourcePoints) { }

        default void moveVertex(
                final String roiId,
                final String partId,
                final String vertexId,
                final Point2D sourcePoint) { }

        default void translateVertices(String roiId, java.util.Set<String> ids, double dx, double dy) { }

        default void insertAfter(
                final String roiId,
                final String partId,
                final String vertexId,
                final Point2D sourcePoint) { }

        default void deleteVertex(
                final String roiId,
                final String partId,
                final String vertexId) { }

        default void translate(
                final String roiId,
                final double sourceDx,
                final double sourceDy) { }

        default void previewRemoveAt(final Point2D sourcePoint) { }

        default void previewRemoveSelected(final java.util.Set<String> ids) { }

        default void previewCut(final List<Point2D> sourceVertices) { }
    }

    private static final double HANDLE_RADIUS = 10;
    private static final double HANDLE_REVEAL_RADIUS = 24;
    private static final double SEGMENT_RADIUS = 8;
    private static final double FREEHAND_SAMPLE_PIXELS = 4;
    private static final Color HANDLE_HALO = new Color(4, 10, 14, 245);
    private static final Color HANDLE_LIGHT = new Color(245, 255, 255, 250);
    private static final Color CYAN = new Color(0, 235, 235, 245);
    private static final Color SUBTRACT = new Color(255, 70, 70, 230);
    private static final Color[] FINISHED_COLORS = {
        new Color(75, 205, 255, 225),
        new Color(130, 230, 120, 225),
        new Color(255, 205, 65, 225),
        new Color(190, 125, 255, 225),
        new Color(255, 130, 95, 225)
    };

    private ReviewerRoiSession.Snapshot snapshot;
    private PreviewMapping sourceToPreview;
    private Listener listener = Listener.NOOP;
    private boolean visible = true;
    private boolean enabled;
    private boolean previewSelected;
    private CaptureMode captureMode = CaptureMode.POLYGON;
    private Drag drag;
    private boolean boxSelectionEnabled;
    private Point hoverScreenPoint;
    private final DotSelection selection = new DotSelection();
    private String selectionRoiId;
    private ManualRoiTrimMode trimMode = ManualRoiTrimMode.NONE;
    private String trimTargetRoiId;
    private List<Point2D> cutVertices = List.of();
    private boolean cutReady;
    private Point2D removeSeed;
    private ReviewerRoiSession.TrimPreview trimPreview;
    private TrimGesture trimGesture;

    void setBoxSelectionEnabled(boolean enabled) {
        boxSelectionEnabled = enabled;
        selection.cancel();
        trimGesture = null;
        drag = null;
    }
    java.util.Set<String> selectedVertexIds() { return selection.ids(); }
    boolean clearSelection() {
        boolean active = selection.dragging() || !selection.ids().isEmpty();
        selection.clear(); drag = null; return active;
    }
    private java.util.Map<String, Point2D> activeScreenPoints(ScreenMapping mapping) {
        final var points = new java.util.LinkedHashMap<String, Point2D>();
        if (snapshot != null) snapshot.activeRoi().filter(ReviewerRoi::visible).ifPresent(roi ->
                roi.parts().forEach(part -> part.vertices().forEach(v ->
                        points.put(v.id(), sourceToScreen(mapping, v.sourcePoint())))));
        return points;
    }

    void restoreSelectedVertexIds(final java.util.Set<String> vertexIds) {
        final java.util.Set<String> ids = java.util.Set.copyOf(
                Objects.requireNonNull(vertexIds, "vertexIds"));
        final ReviewerRoi active = snapshot == null ? null
                : snapshot.activeRoi().orElse(null);
        final java.util.Set<String> available = new java.util.HashSet<>();
        if (active != null) {
            active.parts().forEach(part -> part.vertices().forEach(vertex ->
                    available.add(vertex.id())));
        }
        if (!available.containsAll(ids)) {
            throw new IllegalArgumentException(
                    "Saved ROI point selection references a missing active-ROI point");
        }
        selection.clear();
        ids.stream().sorted().forEach(id -> selection.click(id, true));
        selectionRoiId = snapshot == null
                ? null : snapshot.activeRoiId().orElse(null);
    }

    ManualRoiTrimWorkspaceSnapshot workspaceSnapshot() {
        if (trimMode == ManualRoiTrimMode.NONE) {
            return ManualRoiTrimWorkspaceSnapshot.empty();
        }
        final List<String> selected = trimMode
                == ManualRoiTrimMode.REMOVE_PIECES
                ? selection.ids().stream().sorted().toList() : List.of();
        return new ManualRoiTrimWorkspaceSnapshot(trimMode,
                Optional.ofNullable(trimTargetRoiId), cutVertices, cutReady,
                Optional.ofNullable(removeSeed), selected);
    }

    void restoreWorkspace(
            final ManualRoiTrimWorkspaceSnapshot workspace) {
        final ManualRoiTrimWorkspaceSnapshot saved = Objects.requireNonNull(
                workspace, "workspace");
        trimGesture = null;
        drag = null;
        selection.cancel();
        trimMode = saved.mode();
        trimTargetRoiId = saved.targetRoiId().orElse(null);
        cutVertices = saved.cutVertices();
        cutReady = saved.cutReady();
        removeSeed = saved.removeSeed().orElse(null);
        trimPreview = null;
        if (!saved.selectedVertexIds().isEmpty()) {
            restoreSelectedVertexIds(java.util.Set.copyOf(
                    saved.selectedVertexIds()));
        }
    }

    void setTrimMode(final ManualRoiTrimMode value) {
        final ManualRoiTrimMode checked = Objects.requireNonNull(value,
                "value");
        if (trimMode == checked) {
            return;
        }
        trimGesture = null;
        drag = null;
        selection.cancel();
        trimPreview = null;
        trimMode = checked;
        trimTargetRoiId = checked == ManualRoiTrimMode.NONE || snapshot == null
                ? null : snapshot.activeRoiId().orElse(null);
        cutVertices = List.of();
        cutReady = false;
        removeSeed = null;
    }

    ManualRoiTrimMode trimMode() {
        return trimMode;
    }

    void setTrimPreview(final ReviewerRoiSession.TrimPreview preview) {
        trimPreview = preview;
        if (preview != null) {
            trimTargetRoiId = preview.roiId();
        }
    }

    boolean finishCutDraft() {
        if (trimMode != ManualRoiTrimMode.CUT_POLYGON
                || cutVertices.size() < 3) {
            return false;
        }
        cutReady = true;
        trimTargetRoiId = snapshot == null ? null
                : snapshot.activeRoiId().orElse(null);
        listener.previewCut(cutVertices);
        return true;
    }

    void clearTrimWorkspace() {
        trimMode = ManualRoiTrimMode.NONE;
        trimTargetRoiId = null;
        cutVertices = List.of();
        cutReady = false;
        removeSeed = null;
        trimPreview = null;
        trimGesture = null;
    }


    void setListener(final Listener value) {
        listener = Objects.requireNonNull(value, "value");
    }

    void setState(
            final ReviewerRoiSession.Snapshot value,
            final PreviewMapping mapping) {
        final String activeId = value.activeRoiId().orElse(null);
        if (!Objects.equals(selectionRoiId, activeId)) {
            selection.clear(); drag = null;
            preserveTrimGesture();
        }
        selectionRoiId = activeId;
        snapshot = Objects.requireNonNull(value, "value");
        final var existing = new java.util.HashSet<String>();
        snapshot.activeRoi().ifPresent(roi -> roi.parts().forEach(part ->
                part.vertices().forEach(v -> existing.add(v.id()))));
        selection.retain(existing);
        sourceToPreview = Objects.requireNonNull(mapping, "mapping");
        if (mapping.sourceWidth() != value.sourceWidth()
                || mapping.sourceHeight() != value.sourceHeight()) {
            throw new IllegalArgumentException(
                    "Manual ROI source and preview mapping must match");
        }
        if (trimPreview != null
                && (trimPreview.baseRevision() != value.revision()
                    || !Objects.equals(activeId, trimPreview.roiId()))) {
            trimPreview = null;
        }
    }

    void setEnabled(final boolean value) {
        enabled = value;
        if (!enabled) {
            preserveTrimGesture();
            drag = null;
            selection.cancel();
            hoverScreenPoint = null;
        }
    }

    boolean enabled() {
        return enabled;
    }

    void setVisible(final boolean value) {
        visible = value;
        if (!visible) {
            preserveTrimGesture();
            drag = null;
            selection.cancel();
            hoverScreenPoint = null;
        }
    }

    boolean visible() {
        return visible;
    }

    boolean updateHover(final Point screenPoint, final boolean overTissue) {
        final Point next = visible && enabled && overTissue && screenPoint != null
                ? new Point(screenPoint) : null;
        if (Objects.equals(hoverScreenPoint, next)) {
            return false;
        }
        hoverScreenPoint = next;
        return true;
    }

    void clearHover() {
        hoverScreenPoint = null;
    }

    void setPreviewSelected(final boolean value) {
        previewSelected = value;
    }

    boolean previewSelected() {
        return previewSelected;
    }

    void setCaptureMode(final CaptureMode value) {
        captureMode = Objects.requireNonNull(value, "value");
        drag = null;
    }

    CaptureMode captureMode() {
        return captureMode;
    }

    boolean cancelGesture() {
        final boolean active = drag != null || selection.dragging()
                || trimGesture != null;
        preserveTrimGesture();
        drag = null; selection.cancel();
        return active;
    }

    boolean press(
            final MouseEvent event,
            final ScreenMapping mapping) {
        if (!visible || !enabled || snapshot == null
                || sourceToPreview == null) {
            return false;
        }
        if (trimMode != ManualRoiTrimMode.NONE) {
            return trimPress(event, mapping);
        }
        final Point point = event.getPoint();
        if (boxSelectionEnabled && event.getButton() == MouseEvent.BUTTON1
                && snapshot.activeRoi().filter(roi -> roi.finished() && roi.visible()).isPresent()) {
            final var points = activeScreenPoints(mapping);
            final String hit = points.entrySet().stream()
                    .filter(e -> point.distance(e.getValue().x(), e.getValue().y()) <= HANDLE_RADIUS)
                    .min(java.util.Comparator.comparingDouble(e -> point.distance(e.getValue().x(), e.getValue().y())))
                    .map(java.util.Map.Entry::getKey).orElse(null);
            if (hit != null) {
                selection.click(hit, DotSelection.additive(event));
                if (!DotSelection.additive(event)) {
                    drag = Drag.vertices(selectionRoiId, selection.ids(),
                            screenToSource(mapping, point), point);
                }
            } else selection.begin(point, DotSelection.additive(event));
            return true;
        }
        final Optional<VertexHit> activeVertex = nearestActiveVertex(
                mapping, point);
        final boolean subtractionHole = isSubtractionHoleAt(mapping, point);
        final Optional<SegmentHit> activeEdge = nearestFinishedActiveSegment(
                mapping, point);
        if (event.getButton() == MouseEvent.BUTTON1
                && event.isAltDown() && !boxSelectionEnabled) {
            final ReviewerRoi active = snapshot.activeRoi().orElse(null);
            if (active != null && active.finished() && active.visible()
                    && (roiArea(active, mapping, false).contains(point)
                        || activeVertex.isPresent()
                        || activeEdge.isPresent())) {
                drag = Drag.translate(active.id(), screenToSource(mapping, point), point);
                return true;
            }
        }
        if (subtractionHole && activeVertex.isEmpty()
                && activeEdge.isEmpty()) {
            // A hole is empty space in the active ROI. Do not let a click
            // pass through it and select or move another overlapping ROI.
            return true;
        }
        final Optional<VertexHit> vertex = activeVertex;
        if (event.getButton() == MouseEvent.BUTTON3) {
            vertex.ifPresent(hit -> listener.deleteVertex(
                    hit.roi().id(), hit.part().id(), hit.vertex().id()));
            return vertex.isPresent();
        }
        if (event.getButton() != MouseEvent.BUTTON1) {
            return false;
        }
        if (vertex.isPresent()) {
            final VertexHit hit = vertex.orElseThrow();
            listener.select(hit.roi().id());
            drag = Drag.vertex(hit.roi().id(), hit.part().id(),
                    hit.vertex().id(), hit.vertex().sourcePoint(), point);
            return true;
        }
        final Point2D source = screenToSource(mapping, point);
        if (!insideSource(source)) {
            return false;
        }
        if (event.isShiftDown()) {
            final Optional<SegmentHit> segment = nearestActiveSegment(
                    mapping, point);
            if (segment.isPresent()) {
                final SegmentHit hit = segment.orElseThrow();
                listener.insertAfter(hit.roiId(), hit.partId(),
                        hit.afterVertexId(), source);
                return true;
            }
        }
        final ReviewerRoi active = snapshot.activeRoi().orElse(null);
        final ReviewerRoiPart activePart = snapshot.activePart().orElse(null);
        if (activePart != null && !activePart.finished()) {
            if (captureMode == CaptureMode.FREEHAND) {
                drag = Drag.freehand(point, source);
            } else {
                listener.addVertex(source);
            }
            return true;
        }
        if (activeEdge.isPresent()) {
            final SegmentHit hit = activeEdge.orElseThrow();
            final ReviewerRoi roi = snapshot.activeRoi().orElseThrow();
            final ReviewerRoiPart part = roi.parts().stream()
                    .filter(candidate -> candidate.id().equals(hit.partId()))
                    .findFirst().orElseThrow();
            final List<ReviewerRoiVertex> vertices = part.vertices();
            final int firstIndex = vertexIndex(vertices, hit.afterVertexId());
            final String secondVertexId = vertices.get(
                    (firstIndex + 1) % vertices.size()).id();
            drag = Drag.edge(hit.roiId(), hit.partId(),
                    hit.afterVertexId(), secondVertexId,
                    screenToSource(mapping, point), point);
            return true;
        }
        final Optional<ReviewerRoi> body = roiAt(mapping, point);
        if (body.isPresent()) {
            final ReviewerRoi selected = body.orElseThrow();
            listener.select(selected.id());
            drag = Drag.translate(selected.id(), source, point);
            return true;
        }
        return active != null;
    }

    boolean drag(
            final MouseEvent event,
            final ScreenMapping mapping) {
        if (!visible || !enabled) return false;
        if (trimGesture != null) {
            return trimDrag(event, mapping);
        }
        if (selection.dragging()) { selection.drag(event.getPoint()); return true; }
        if (drag == null) return false;
        final Point point = event.getPoint();
        final Point2D source = clampToSource(screenToSource(mapping, point));
        if (drag.kind == DragKind.FREEHAND) {
            if (drag.lastScreen.distance(point) >= FREEHAND_SAMPLE_PIXELS) {
                drag.freehandPoints.add(source);
                drag.lastScreen = point;
            }
        } else {
            drag.currentSource = source;
            drag.lastScreen = point;
        }
        return true;
    }

    boolean release(
            final MouseEvent event,
            final ScreenMapping mapping) {
        if (!visible || !enabled) return false;
        if (trimGesture != null) {
            return trimRelease(event, mapping);
        }
        if (selection.dragging()) {
            selection.finish(event.getPoint(), activeScreenPoints(mapping)); return true;
        }
        if (drag == null) return false;
        drag(event, mapping);
        final Drag committed = drag;
        drag = null;
        if (committed.kind == DragKind.VERTICES) {
            if (committed.startScreen.distance(committed.lastScreen) > 1)
                listener.translateVertices(committed.roiId, selection.ids(),
                        committed.currentSource.x() - committed.startSource.x(),
                        committed.currentSource.y() - committed.startSource.y());
        } else if (committed.kind == DragKind.VERTEX) {
            if (committed.startScreen.distance(committed.lastScreen) > 1) {
                listener.moveVertex(committed.roiId,
                        committed.partId, committed.vertexId,
                        committed.currentSource);
            }
        } else if (committed.kind == DragKind.EDGE) {
            if (committed.startScreen.distance(committed.lastScreen) > 1) {
                listener.translateVertices(committed.roiId,
                        committed.translatedVertexIds,
                        committed.currentSource.x() - committed.startSource.x(),
                        committed.currentSource.y() - committed.startSource.y());
            }
        } else if (committed.kind == DragKind.TRANSLATE) {
            final double dx = committed.currentSource.x()
                    - committed.startSource.x();
            final double dy = committed.currentSource.y()
                    - committed.startSource.y();
            if (Math.hypot(dx, dy) > 1e-9) {
                listener.translate(committed.roiId, dx, dy);
            }
        } else if (committed.kind == DragKind.FREEHAND) {
            listener.addFreehandVertices(
                    deduplicate(committed.freehandPoints));
        }
        return true;
    }

    void paint(
            final Graphics2D graphics,
            final ScreenMapping mapping,
            final int paneTop,
            final int paneWidth,
            final int paneHeight) {
        if (!visible || snapshot == null || sourceToPreview == null) {
            return;
        }
        final var oldClip = graphics.getClip();
        graphics.clip(new Rectangle2D.Double(
                0, paneTop, paneWidth, paneHeight));
        if (previewSelected) {
            final Area outside = new Area(new Rectangle2D.Double(
                    0, paneTop, paneWidth, paneHeight));
            final Area selected = new Area();
            for (final ReviewerRoi roi : snapshot.rois()) {
                if (roi.finished() && roi.selectedForExport()) {
                    selected.add(roiArea(roi, mapping, false));
                }
            }
            outside.subtract(selected);
            graphics.setColor(new Color(0, 0, 0, 204));
            graphics.fill(outside);
        }

        int colorIndex = 0;
        for (final ReviewerRoi roi : snapshot.rois()) {
            if (!roi.visible()) {
                colorIndex++;
                continue;
            }
            final boolean active = snapshot.activeRoiId()
                    .equals(Optional.of(roi.id()));
            final Color color = active ? CYAN
                    : FINISHED_COLORS[colorIndex % FINISHED_COLORS.length];
            if (roi.finished()) {
                graphics.setColor(new Color(color.getRed(), color.getGreen(),
                        color.getBlue(), active ? 40 : 30));
                graphics.fill(roiArea(roi, mapping, true));
            }
            for (final ReviewerRoiPart part : roi.parts()) {
                final Path2D path = path(part, mapping, active);
                graphics.setColor(part.operation()
                        == RoiPartOperation.SUBTRACT ? SUBTRACT : color);
                graphics.setStroke(new BasicStroke(active ? 1.7f : 1.3f,
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                graphics.draw(path);
                if (active && enabled) {
                    drawHandles(graphics, roi, part, mapping);
                }
            }
            colorIndex++;
        }
        if (drag != null && drag.kind == DragKind.FREEHAND
                && drag.freehandPoints.size() > 1) {
            graphics.setColor(CYAN);
            graphics.setStroke(new BasicStroke(2.2f));
            final Path2D stroke = new Path2D.Double();
            boolean first = true;
            for (final Point2D source : drag.freehandPoints) {
                final Point2D screen = sourceToScreen(mapping, source);
                if (first) {
                    stroke.moveTo(screen.x(), screen.y());
                    first = false;
                } else {
                    stroke.lineTo(screen.x(), screen.y());
                }
            }
            graphics.draw(stroke);
        }
        paintTrimDraft(graphics, mapping);
        paintTrimPreview(graphics, mapping);
        selection.paint(graphics);
        graphics.setClip(oldClip);
    }

    private boolean trimPress(final MouseEvent event,
            final ScreenMapping mapping) {
        if (event.getButton() != MouseEvent.BUTTON1) {
            return true;
        }
        final ReviewerRoi active = snapshot.activeRoi().orElse(null);
        if (active == null || !active.finished() || !active.visible()) {
            return true;
        }
        if (trimTargetRoiId == null) {
            trimTargetRoiId = active.id();
        }
        if (!trimTargetRoiId.equals(active.id())) {
            return true;
        }
        final Point screen = event.getPoint();
        final Point2D source = screenToSource(mapping, screen);
        if (!insideSource(source)) {
            return true;
        }
        trimPreview = null;
        if (trimMode == ManualRoiTrimMode.REMOVE_PIECES) {
            final VertexHit hit = nearestVertex(mapping, screen)
                    .filter(candidate -> candidate.roi().id()
                            .equals(active.id()))
                    .orElse(null);
            final boolean clickedVertex = hit != null;
            if (clickedVertex) {
                selection.click(hit.vertex().id(),
                        DotSelection.additive(event));
            }
            selection.begin(screen, DotSelection.additive(event));
            trimGesture = TrimGesture.remove(source, screen,
                    clickedVertex);
        } else if (trimMode == ManualRoiTrimMode.CUT_RECTANGLE) {
            cutReady = false;
            cutVertices = rectanglePoints(source, source);
            trimGesture = TrimGesture.rectangle(source, screen);
        } else if (trimMode == ManualRoiTrimMode.CUT_FREEHAND) {
            cutReady = false;
            trimGesture = TrimGesture.freehand(source, screen);
            cutVertices = List.of(source);
        } else if (trimMode == ManualRoiTrimMode.CUT_POLYGON) {
            cutReady = false;
            cutVertices = append(cutVertices, source);
        }
        return true;
    }

    private boolean trimDrag(final MouseEvent event,
            final ScreenMapping mapping) {
        final Point screen = event.getPoint();
        final Point2D source = clampToSource(screenToSource(mapping, screen));
        if (trimGesture.kind == TrimGestureKind.REMOVE_SELECTION) {
            selection.drag(screen);
        } else if (trimGesture.kind == TrimGestureKind.RECTANGLE) {
            trimGesture.currentSource = source;
            trimGesture.lastScreen = screen;
            cutVertices = rectanglePoints(trimGesture.startSource, source);
        } else if (trimGesture.kind == TrimGestureKind.FREEHAND) {
            if (trimGesture.lastScreen.distance(screen)
                    >= FREEHAND_SAMPLE_PIXELS) {
                trimGesture.points.add(source);
                trimGesture.lastScreen = screen;
                cutVertices = deduplicate(trimGesture.points);
            }
        }
        return true;
    }

    private boolean trimRelease(final MouseEvent event,
            final ScreenMapping mapping) {
        final TrimGesture completed = trimGesture;
        trimDrag(event, mapping);
        trimGesture = null;
        if (completed.kind == TrimGestureKind.REMOVE_SELECTION) {
            if (completed.startScreen.distance(event.getPoint()) > 3) {
                selection.finish(event.getPoint(),
                        activeScreenPoints(mapping));
                removeSeed = null;
                if (!selection.ids().isEmpty()) {
                    listener.previewRemoveSelected(selection.ids());
                }
            } else {
                selection.cancel();
                if (completed.clickedVertex) {
                    removeSeed = null;
                    if (!selection.ids().isEmpty()) {
                        listener.previewRemoveSelected(selection.ids());
                    }
                } else {
                    removeSeed = completed.startSource;
                    listener.previewRemoveAt(completed.startSource);
                }
            }
        } else if (completed.kind == TrimGestureKind.RECTANGLE) {
            cutVertices = rectanglePoints(completed.startSource,
                    completed.currentSource);
            if (Math.abs(completed.currentSource.x()
                    - completed.startSource.x()) > 1e-9
                    && Math.abs(completed.currentSource.y()
                    - completed.startSource.y()) > 1e-9) {
                cutReady = true;
                listener.previewCut(cutVertices);
            }
        } else if (completed.kind == TrimGestureKind.FREEHAND) {
            final Point2D finalPoint = clampToSource(
                    screenToSource(mapping, event.getPoint()));
            if (completed.points.isEmpty()
                    || !completed.points.get(completed.points.size() - 1)
                            .equals(finalPoint)) {
                completed.points.add(finalPoint);
            }
            cutVertices = deduplicate(completed.points);
            if (cutVertices.size() >= 3) {
                cutReady = true;
                listener.previewCut(cutVertices);
            }
        }
        return true;
    }

    private void preserveTrimGesture() {
        if (trimGesture == null) {
            return;
        }
        if (trimGesture.kind == TrimGestureKind.RECTANGLE) {
            cutVertices = rectanglePoints(trimGesture.startSource,
                    trimGesture.currentSource);
            cutReady = false;
        } else if (trimGesture.kind == TrimGestureKind.FREEHAND) {
            cutVertices = deduplicate(trimGesture.points);
            cutReady = false;
        } else if (trimGesture.kind == TrimGestureKind.REMOVE_SELECTION) {
            selection.cancel();
        }
        trimGesture = null;
    }

    private void paintTrimDraft(final Graphics2D graphics,
            final ScreenMapping mapping) {
        if (!enabled || trimMode == ManualRoiTrimMode.NONE
                || cutVertices.isEmpty()) {
            return;
        }
        final Path2D path = sourcePath(cutVertices, mapping, cutReady);
        graphics.setColor(new Color(255, 220, 60, cutReady ? 90 : 235));
        graphics.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND, 10, new float[] {6, 4}, 0));
        if (cutReady) {
            graphics.fill(path);
        }
        graphics.draw(path);
        if (trimMode == ManualRoiTrimMode.CUT_POLYGON && !cutReady) {
            for (final Point2D vertex : cutVertices) {
                final Point2D point = sourceToScreen(mapping, vertex);
                graphics.fillOval((int) Math.round(point.x()) - 3,
                        (int) Math.round(point.y()) - 3, 6, 6);
            }
        }
    }

    private void paintTrimPreview(final Graphics2D graphics,
            final ScreenMapping mapping) {
        if (!enabled || trimPreview == null
                || trimPreview.affectedComponents().isEmpty()) {
            return;
        }
        final Area area = new Area();
        for (final List<ReviewerRoiSession.TrimContour> component
                : trimPreview.affectedComponents()) {
            final Area part = new Area();
            for (final ReviewerRoiSession.TrimContour contour : component) {
                final Area polygon = new Area(sourcePath(
                        contour.vertices(), mapping, true));
                if (contour.operation() == RoiPartOperation.ADD) {
                    part.add(polygon);
                } else {
                    part.subtract(polygon);
                }
            }
            area.add(part);
        }
        graphics.setColor(trimPreview.status()
                == ReviewerRoiSession.TrimStatus.WOULD_EMPTY_ROI
                ? new Color(255, 120, 30, 105)
                : new Color(255, 55, 80, 105));
        graphics.fill(area);
        graphics.setColor(new Color(255, 220, 185, 240));
        graphics.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND, 10, new float[] {7, 4}, 0));
        graphics.draw(area);
    }

    private Path2D sourcePath(final List<Point2D> points,
            final ScreenMapping mapping, final boolean close) {
        final Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        if (points.isEmpty()) {
            return path;
        }
        final Point2D first = sourceToScreen(mapping, points.get(0));
        path.moveTo(first.x(), first.y());
        for (int index = 1; index < points.size(); index++) {
            final Point2D point = sourceToScreen(mapping,
                    points.get(index));
            path.lineTo(point.x(), point.y());
        }
        if (close && points.size() >= 3) {
            path.closePath();
        }
        return path;
    }

    private static List<Point2D> rectanglePoints(final Point2D first,
            final Point2D second) {
        return List.of(first, new Point2D(second.x(), first.y()), second,
                new Point2D(first.x(), second.y()));
    }

    private static List<Point2D> append(final List<Point2D> current,
            final Point2D point) {
        final List<Point2D> result = new ArrayList<>(current);
        result.add(point);
        return List.copyOf(result);
    }

    private void drawHandles(
            final Graphics2D graphics,
            final ReviewerRoi roi,
            final ReviewerRoiPart part,
            final ScreenMapping mapping) {
        for (final ReviewerRoiVertex vertex : part.vertices()) {
            if (!showHandle(roi, part, vertex, mapping)) {
                continue;
            }
            final Point2D source = liveSourcePoint(
                    roi.id(), part.id(), vertex);
            final Point2D screen = sourceToScreen(mapping, source);
            // The visible handle remains screen-sized while its independent
            // 10-screen-pixel hit radius stays easy to acquire.
            final boolean moving = drag != null
                    && drag.roiId.equals(roi.id())
                    && (drag.kind == DragKind.VERTEX
                            && drag.partId.equals(part.id())
                            && drag.vertexId.equals(vertex.id())
                        || drag.translatedVertexIds.contains(vertex.id()));
            final int x = (int) Math.round(screen.x());
            final int y = (int) Math.round(screen.y());
            if (selection.contains(vertex.id())) {
                graphics.setColor(new Color(255, 220, 60));
                graphics.setStroke(new BasicStroke(2));
                graphics.drawOval(x - 7, y - 7, 14, 14);
            }
            if (moving) {
                graphics.setColor(HANDLE_HALO);
                graphics.fillOval(x - 6, y - 6, 13, 13);
                graphics.setColor(HANDLE_LIGHT);
                graphics.fillOval(x - 4, y - 4, 9, 9);
                graphics.setColor(CYAN);
                graphics.fillOval(x - 3, y - 3, 7, 7);
            } else {
                graphics.setColor(HANDLE_HALO);
                graphics.fillOval(x - 4, y - 4, 9, 9);
                graphics.setColor(HANDLE_LIGHT);
                graphics.fillOval(x - 3, y - 3, 7, 7);
                graphics.setColor(CYAN);
                graphics.fillOval(x - 2, y - 2, 5, 5);
            }
        }
    }

    private boolean showHandle(
            final ReviewerRoi roi,
            final ReviewerRoiPart part,
            final ReviewerRoiVertex vertex,
            final ScreenMapping mapping) {
        if (boxSelectionEnabled || !part.finished()) {
            return true;
        }
        if (selection.contains(vertex.id())) {
            return true;
        }
        if (drag != null && drag.roiId.equals(roi.id())
                && (drag.kind == DragKind.VERTEX
                        && drag.partId.equals(part.id())
                        && drag.vertexId.equals(vertex.id())
                    || drag.translatedVertexIds.contains(vertex.id()))) {
            return true;
        }
        if (hoverScreenPoint == null) {
            return false;
        }
        final Point2D screen = sourceToScreen(mapping, vertex.sourcePoint());
        return hoverScreenPoint.distance(screen.x(), screen.y())
                <= HANDLE_REVEAL_RADIUS;
    }

    private Area roiArea(
            final ReviewerRoi roi,
            final ScreenMapping mapping,
            final boolean live) {
        final Area additions = new Area();
        final Area subtractions = new Area();
        for (final ReviewerRoiPart part : roi.parts()) {
            if (!part.finished()) {
                continue;
            }
            final Area contribution = new Area(path(part, mapping,
                    live && snapshot.activeRoiId()
                            .equals(Optional.of(roi.id()))));
            if (part.operation() == RoiPartOperation.ADD) {
                additions.add(contribution);
            } else {
                subtractions.add(contribution);
            }
        }
        additions.subtract(subtractions);
        return additions;
    }

    private Path2D path(
            final ReviewerRoiPart part,
            final ScreenMapping mapping,
            final boolean live) {
        final Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        boolean first = true;
        for (final ReviewerRoiVertex vertex : part.vertices()) {
            final Point2D source = live
                    ? liveSourcePoint(snapshot.activeRoiId().orElse(""),
                            part.id(), vertex)
                    : vertex.sourcePoint();
            final Point2D screen = sourceToScreen(mapping, source);
            if (first) {
                path.moveTo(screen.x(), screen.y());
                first = false;
            } else {
                path.lineTo(screen.x(), screen.y());
            }
        }
        if (part.finished() && part.vertices().size() >= 3) {
            path.closePath();
        }
        return path;
    }

    private Point2D liveSourcePoint(
            final String roiId,
            final String partId,
            final ReviewerRoiVertex vertex) {
        if (drag == null || !drag.roiId.equals(roiId)) {
            return vertex.sourcePoint();
        }
        if (drag.kind == DragKind.VERTEX
                && drag.partId.equals(partId)
                && drag.vertexId.equals(vertex.id())) {
            return drag.currentSource;
        }
        if (drag.kind == DragKind.TRANSLATE
                || drag.kind == DragKind.EDGE
                        && drag.translatedVertexIds.contains(vertex.id())
                || drag.kind == DragKind.VERTICES && selection.contains(vertex.id())) {
            return new Point2D(vertex.sourcePoint().x()
                    + drag.currentSource.x() - drag.startSource.x(),
                    vertex.sourcePoint().y()
                    + drag.currentSource.y() - drag.startSource.y());
        }
        return vertex.sourcePoint();
    }

    private Optional<VertexHit> nearestVertex(
            final ScreenMapping mapping,
            final Point point) {
        VertexHit best = null;
        double distance = HANDLE_RADIUS;
        final List<ReviewerRoi> ordered = new ArrayList<>(snapshot.rois());
        java.util.Collections.reverse(ordered);
        for (final ReviewerRoi roi : ordered) {
            if (!roi.visible()) {
                continue;
            }
            for (final ReviewerRoiPart part : roi.parts()) {
                for (final ReviewerRoiVertex vertex : part.vertices()) {
                    final double candidate = point.distance(
                            awt(sourceToScreen(mapping,
                                    vertex.sourcePoint())));
                    if (candidate <= distance) {
                        distance = candidate;
                        best = new VertexHit(roi, part, vertex);
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private Optional<VertexHit> nearestActiveVertex(
            final ScreenMapping mapping,
            final Point point) {
        final ReviewerRoi roi = snapshot.activeRoi().orElse(null);
        if (roi == null || !roi.visible()) {
            return Optional.empty();
        }
        VertexHit best = null;
        double distance = HANDLE_RADIUS;
        for (final ReviewerRoiPart part : roi.parts()) {
            for (final ReviewerRoiVertex vertex : part.vertices()) {
                final Point2D screen = sourceToScreen(mapping,
                        vertex.sourcePoint());
                final double candidate = point.distance(screen.x(), screen.y());
                if (candidate <= distance) {
                    distance = candidate;
                    best = new VertexHit(roi, part, vertex);
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private Optional<SegmentHit> nearestActiveSegment(
            final ScreenMapping mapping,
            final Point point) {
        final ReviewerRoi roi = snapshot.activeRoi().orElse(null);
        if (roi == null) {
            return Optional.empty();
        }
        SegmentHit best = null;
        double distance = SEGMENT_RADIUS;
        for (final ReviewerRoiPart part : roi.parts()) {
            final List<ReviewerRoiVertex> vertices = part.vertices();
            final int edges = part.finished() ? vertices.size()
                    : Math.max(0, vertices.size() - 1);
            for (int index = 0; index < edges; index++) {
                final ReviewerRoiVertex first = vertices.get(index);
                final ReviewerRoiVertex second = vertices.get(
                        (index + 1) % vertices.size());
                final Point2D a = sourceToScreen(mapping,
                        first.sourcePoint());
                final Point2D b = sourceToScreen(mapping,
                        second.sourcePoint());
                final double candidate = Line2D.ptSegDist(a.x(), a.y(),
                        b.x(), b.y(), point.x, point.y);
                if (candidate <= distance) {
                    distance = candidate;
                    best = new SegmentHit(roi.id(), part.id(), first.id());
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private Optional<SegmentHit> nearestFinishedActiveSegment(
            final ScreenMapping mapping,
            final Point point) {
        final ReviewerRoi roi = snapshot.activeRoi().orElse(null);
        if (roi == null || !roi.visible() || !roi.finished()) {
            return Optional.empty();
        }
        SegmentHit best = null;
        double distance = SEGMENT_RADIUS;
        for (final ReviewerRoiPart part : roi.parts()) {
            if (!part.finished()) {
                continue;
            }
            final List<ReviewerRoiVertex> vertices = part.vertices();
            for (int index = 0; index < vertices.size(); index++) {
                final ReviewerRoiVertex first = vertices.get(index);
                final ReviewerRoiVertex second = vertices.get(
                        (index + 1) % vertices.size());
                final Point2D a = sourceToScreen(mapping,
                        first.sourcePoint());
                final Point2D b = sourceToScreen(mapping,
                        second.sourcePoint());
                final double candidate = Line2D.ptSegDist(a.x(), a.y(),
                        b.x(), b.y(), point.x, point.y);
                if (candidate <= distance) {
                    distance = candidate;
                    best = new SegmentHit(roi.id(), part.id(), first.id());
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private boolean isSubtractionHoleAt(
            final ScreenMapping mapping,
            final Point point) {
        final List<ReviewerRoi> ordered = new ArrayList<>(snapshot.rois());
        java.util.Collections.reverse(ordered);
        for (final ReviewerRoi roi : ordered) {
            if (!roi.visible() || !roi.finished()) {
                continue;
            }
            // Honor the topmost finished outline. A positive area from a
            // higher ROI is a real target even when it overlaps a lower
            // ROI's subtraction hole.
            if (roiArea(roi, mapping, false).contains(point)) {
                return false;
            }
            boolean insideAddition = false;
            boolean insideSubtraction = false;
            for (final ReviewerRoiPart part : roi.parts()) {
                if (!part.finished()) {
                    continue;
                }
                final boolean contains = new Area(path(part, mapping, false))
                        .contains(point);
                if (part.operation() == RoiPartOperation.ADD) {
                    insideAddition |= contains;
                } else {
                    insideSubtraction |= contains;
                }
            }
            if (insideAddition && insideSubtraction) {
                return true;
            }
        }
        return false;
    }

    private Optional<ReviewerRoi> roiAt(
            final ScreenMapping mapping,
            final Point point) {
        final List<ReviewerRoi> ordered = new ArrayList<>(snapshot.rois());
        java.util.Collections.reverse(ordered);
        return ordered.stream().filter(ReviewerRoi::visible)
                .filter(ReviewerRoi::finished)
                .filter(roi -> roiArea(roi, mapping, false)
                        .contains(point)).findFirst();
    }

    private Point2D screenToSource(
            final ScreenMapping mapping,
            final Point point) {
        return sourceToPreview.previewToSource(mapping.screenToPreview(
                new Point2D(point.x, point.y)));
    }

    private Point2D sourceToScreen(
            final ScreenMapping mapping,
            final Point2D source) {
        return mapping.previewToScreen(
                sourceToPreview.sourceToPreview(source));
    }

    private boolean insideSource(final Point2D source) {
        return source.x() >= 0 && source.y() >= 0
                && source.x() <= snapshot.sourceWidth() - 1.0
                && source.y() <= snapshot.sourceHeight() - 1.0;
    }

    private Point2D clampToSource(final Point2D source) {
        return new Point2D(
                Math.max(0, Math.min(snapshot.sourceWidth() - 1.0,
                        source.x())),
                Math.max(0, Math.min(snapshot.sourceHeight() - 1.0,
                        source.y())));
    }

    private static Point awt(final Point2D point) {
        return new Point((int) Math.round(point.x()),
                (int) Math.round(point.y()));
    }

    private static int vertexIndex(
            final List<ReviewerRoiVertex> vertices,
            final String vertexId) {
        for (int index = 0; index < vertices.size(); index++) {
            if (vertices.get(index).id().equals(vertexId)) {
                return index;
            }
        }
        throw new IllegalArgumentException("ROI edge endpoint no longer exists");
    }

    private static List<Point2D> deduplicate(
            final List<Point2D> input) {
        final List<Point2D> result = new ArrayList<>();
        for (final Point2D point : input) {
            if (result.isEmpty() || !result.get(result.size() - 1)
                    .equals(point)) {
                result.add(point);
            }
        }
        return List.copyOf(result);
    }

    private record VertexHit(
            ReviewerRoi roi,
            ReviewerRoiPart part,
            ReviewerRoiVertex vertex) {
    }

    private record SegmentHit(
            String roiId,
            String partId,
            String afterVertexId) {
    }

    private enum TrimGestureKind {
        REMOVE_SELECTION,
        RECTANGLE,
        FREEHAND
    }

    private static final class TrimGesture {
        private final TrimGestureKind kind;
        private final Point2D startSource;
        private Point2D currentSource;
        private final Point startScreen;
        private Point lastScreen;
        private final boolean clickedVertex;
        private final List<Point2D> points;

        private TrimGesture(final TrimGestureKind kind,
                final Point2D startSource, final Point startScreen,
                final boolean clickedVertex,
                final List<Point2D> points) {
            this.kind = kind;
            this.startSource = startSource;
            this.currentSource = startSource;
            this.startScreen = startScreen;
            this.lastScreen = startScreen;
            this.clickedVertex = clickedVertex;
            this.points = points;
        }

        private static TrimGesture remove(final Point2D source,
                final Point screen, final boolean clickedVertex) {
            return new TrimGesture(TrimGestureKind.REMOVE_SELECTION,
                    source, screen, clickedVertex, new ArrayList<>());
        }

        private static TrimGesture rectangle(final Point2D source,
                final Point screen) {
            return new TrimGesture(TrimGestureKind.RECTANGLE, source, screen,
                    false, new ArrayList<>());
        }

        private static TrimGesture freehand(final Point2D source,
                final Point screen) {
            final ArrayList<Point2D> points = new ArrayList<>();
            points.add(source);
            return new TrimGesture(TrimGestureKind.FREEHAND, source, screen,
                    false, points);
        }
    }

    private enum DragKind {
        VERTEX,
        VERTICES,
        EDGE,
        TRANSLATE,
        FREEHAND
    }

    private static final class Drag {
        private final DragKind kind;
        private final String roiId;
        private final String partId;
        private final String vertexId;
        private final Set<String> translatedVertexIds;
        private final Point2D startSource;
        private Point2D currentSource;
        private final Point startScreen;
        private Point lastScreen;
        private final List<Point2D> freehandPoints;

        private Drag(
                final DragKind kind,
                final String roiId,
                final String partId,
                final String vertexId,
                final Set<String> translatedVertexIds,
                final Point2D startSource,
                final Point currentScreen,
                final List<Point2D> freehandPoints) {
            this.kind = kind;
            this.roiId = roiId;
            this.partId = partId;
            this.vertexId = vertexId;
            this.translatedVertexIds = Set.copyOf(translatedVertexIds);
            this.startSource = startSource;
            this.currentSource = startSource;
            this.startScreen = currentScreen;
            this.lastScreen = currentScreen;
            this.freehandPoints = freehandPoints;
        }

        static Drag vertex(
                final String roiId,
                final String partId,
                final String vertexId,
                final Point2D source,
                final Point screen) {
            return new Drag(DragKind.VERTEX, roiId, partId, vertexId,
                    Set.of(), source, screen, new ArrayList<>());
        }

        static Drag vertices(
                final String roiId,
                final Set<String> vertexIds,
                final Point2D source,
                final Point screen) {
            return new Drag(DragKind.VERTICES, roiId, "", "",
                    vertexIds, source, screen, new ArrayList<>());
        }

        static Drag edge(
                final String roiId,
                final String partId,
                final String firstVertexId,
                final String secondVertexId,
                final Point2D source,
                final Point screen) {
            return new Drag(DragKind.EDGE, roiId, partId, "",
                    Set.of(firstVertexId, secondVertexId),
                    source, screen, new ArrayList<>());
        }

        static Drag translate(
                final String roiId,
                final Point2D source,
                final Point screen) {
            return new Drag(DragKind.TRANSLATE, roiId, "", "",
                    Set.of(), source, screen, new ArrayList<>());
        }

        static Drag freehand(
                final Point screen,
                final Point2D source) {
            final ArrayList<Point2D> points = new ArrayList<>();
            points.add(source);
            return new Drag(DragKind.FREEHAND, "", "", "",
                    Set.of(), source, screen, points);
        }
    }
}
