package org.atlasalign.plugin.batch;

import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.ArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.IntConsumer;
import javax.swing.*;
import org.atlasalign.core.Point2D;

/** Read-only source-space marker overview; viewport transforms never touch export geometry. */
final class WholeSlideOverviewPanel extends JPanel {
    private final Canvas canvas = new Canvas();
    private final JPanel projectActions = new JPanel(
            new GridLayout(0, 2, 3, 2));
    private final IntConsumer selection;
    private BiConsumer<String, List<Point2D>> markerCompleted = (sectionId, vertices) -> { };
    private Consumer<String> proposalSelection = proposalId -> { };
    private BiConsumer<String, List<Point2D>> proposalEditCompleted = (proposalId, vertices) -> { };
    private BiConsumer<String, List<Point2D>> sectionEditCompleted = (sectionId, vertices) -> { };
    private BiConsumer<String, List<Point2D>> splitLineCompleted = (markerId, line) -> { };
    private final Object buildLock = new Object();
    private SwingWorker<BufferedImage, Void> worker;
    private BatchReviewItem source;
    private int channel, z, t;
    private BufferedImage image;
    private List<Marker> markers = List.of();
    private int selectedIndex;
    private String selectedProposalId;
    private List<List<Point2D>> splitPreview = List.of();
    private String message = "Select a section";
    private double zoom = 1, panX, panY;
    private MarkerMode markerMode = MarkerMode.SELECT;
    private final List<Point2D> polygonDraft = new ArrayList<>();
    private Point2D rectangleAnchor;
    private Point2D rectangleCurrent;
    private Point rectangleViewAnchor;
    private Point2D polygonCursor;
    private JTextArea markingHint;
    private boolean markingEnabled;
    private BatchProjectSession draftSession;
    private String draftSourceId;
    private MarkerDraft activeDraft;

    enum MarkerMode { SELECT, RECTANGLE, POLYGON, EDIT, SPLIT }

    WholeSlideOverviewPanel(final IntConsumer selection) {
        super(new BorderLayout(2, 2));
        this.selection = selection;
        setName("batchWholeSlideOverview");
        setBorder(BorderFactory.createTitledBorder("Whole slide"));
        setPreferredSize(new Dimension(600, 440));
        setMinimumSize(new Dimension(280, 250));
        add(canvas, BorderLayout.CENTER);
        final JPanel controls = new JPanel(new BorderLayout(0, 3));
        final JPanel viewControls = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        addButton(viewControls, "Fit", "batchOverviewFit", () -> { zoom = 1; panX = panY = 0; canvas.repaint(); });
        addButton(viewControls, "−", "batchOverviewZoomOut", () -> changeZoom(1 / 1.5));
        addButton(viewControls, "+", "batchOverviewZoomIn", () -> changeZoom(1.5));
        canvas.setMinimumSize(new Dimension(240, 130));
        canvas.setToolTipText("Drag the slide to pan. Section markers define review crops; anatomical ROIs are drawn inside section review.");
        final JPanel markControls = new JPanel(new GridLayout(0, 2, 3, 3));
        final JToggleButton rectangle = new JToggleButton("Draw rectangle marker");
        rectangle.setName("batchMarkRectangle");
        rectangle.addActionListener(event -> setMarkerMode(
                rectangle.isSelected() ? MarkerMode.RECTANGLE : MarkerMode.SELECT));
        markControls.add(rectangle);
        final JToggleButton polygon = new JToggleButton("Draw polygon marker");
        polygon.setName("batchMarkPolygon");
        polygon.addActionListener(event -> setMarkerMode(
                polygon.isSelected() ? MarkerMode.POLYGON : MarkerMode.SELECT));
        markControls.add(polygon);
        final ButtonGroup markModes = new ButtonGroup();
        markModes.add(rectangle);
        markModes.add(polygon);
        final JButton finishPolygon = new JButton("Finish polygon");
        finishPolygon.setName("batchFinishPolygon");
        finishPolygon.addActionListener(event -> finishPolygon());
        markControls.add(finishPolygon);
        final JButton cancelMarker = new JButton("Cancel mark");
        cancelMarker.setName("batchCancelMarker");
        cancelMarker.addActionListener(event -> cancelMarking());
        markControls.add(cancelMarker);
        final JButton editMarker = new JButton("Move marker");
        editMarker.setName("batchEditMarker");
        editMarker.setToolTipText("Move the selected section-crop marker. This does not edit or move anatomical ROIs.");
        editMarker.addActionListener(event -> setMarkerMode(MarkerMode.EDIT));
        markControls.add(editMarker);
        final JButton splitMarker = new JButton("Split marker");
        splitMarker.setName("batchSplitMarker");
        splitMarker.setToolTipText("Draw a line across the selected section marker, inspect both crop proposals, then commit them separately.");
        splitMarker.addActionListener(event -> setMarkerMode(MarkerMode.SPLIT));
        markControls.add(splitMarker);
        markingHint = new JTextArea(
                "Section markers define review-crop bounds; anatomical ROIs are drawn inside section review.",
                2, 1);
        markingHint.setEditable(false);
        markingHint.setFocusable(false);
        markingHint.setOpaque(false);
        markingHint.setLineWrap(true);
        markingHint.setWrapStyleWord(true);
        markingHint.setFont(new JLabel().getFont());
        markingHint.setName("batchMarkerInstructions");
        projectActions.setName("batchMarkerActionBar");
        final JPanel drawingControls = new JPanel(new BorderLayout(0, 3));
        drawingControls.add(markControls, BorderLayout.NORTH);
        drawingControls.add(projectActions, BorderLayout.CENTER);
        controls.add(viewControls, BorderLayout.NORTH);
        controls.add(drawingControls, BorderLayout.CENTER);
        controls.add(markingHint, BorderLayout.SOUTH);
        add(controls, BorderLayout.SOUTH);
    }

    void setProjectActions(final List<? extends Component> actions) {
        projectActions.removeAll();
        actions.forEach(projectActions::add);
        projectActions.revalidate();
        projectActions.repaint();
    }

    private void addButton(JPanel panel, String text, String name, Runnable action) {
        final JButton button = new JButton(text);
        button.setName(name);
        button.addActionListener(event -> action.run());
        panel.add(button);
    }

    private void changeZoom(final double factor) {
        final double previous = zoom;
        zoom = Math.max(1, Math.min(16, zoom * factor));
        panX *= zoom / previous;
        panY *= zoom / previous;
        if (zoom == 1) panX = panY = 0;
        canvas.repaint();
    }

    void showSections(final List<BatchReviewItem> items, final int selected, final int requestedChannel) {
        if (items.isEmpty()) return;
        persistActiveDraft();
        draftSession = null;
        activeDraft = null;
        draftSourceId = null;
        clearDraftFields();
        final BatchReviewItem next = items.get(selected);
        showSource(next, markersFor(items, next), selected, null,
                requestedChannel);
    }

    void showProject(final BatchProjectSession project,
            final int requestedChannel) {
        if (draftSession != project) {
            persistActiveDraft();
            activeDraft = null;
            clearDraftFields();
            draftSourceId = null;
            draftSession = project;
        }
        final BatchReviewItem selectedItem = project.items().isEmpty()
                ? null : project.items().get(project.selectedIndex());
        final SlideSectionProposal selectedProposal = project.selectedProposal()
                .orElse(null);
        final BatchSourceContext context = selectedProposal != null
                ? project.source(selectedProposal.sourceId()).orElseThrow()
                : selectedItem != null
                        ? BatchSourceContext.from(selectedItem.source(),
                                selectedItem.verifiedSource())
                        : project.primarySource().orElse(null);
        if (context == null) {
            clearSource();
            return;
        }
        final BatchReviewItem previewSource = sourcePreviewItem(context);
        final List<Marker> projectMarkers = markersForProject(project.items(),
                project.proposals(), context.id());
        showSource(previewSource, projectMarkers,
                selectedItem == null ? -1 : project.selectedIndex(),
                selectedProposal == null ? null : selectedProposal.id(),
                requestedChannel);
    }

    private void showSource(
            final BatchReviewItem next,
            final List<Marker> nextMarkers,
            final int selected,
            final String selectedPendingId,
            final int requestedChannel) {
        final String nextDraftSourceId = BatchSourceContext.stableId(
                next.section().sourceName(), next.verifiedSource());
        if (!nextDraftSourceId.equals(draftSourceId)) {
            persistActiveDraft();
            clearDraftFields();
            draftSourceId = nextDraftSourceId;
            activeDraft = draftSession == null ? null
                    : draftSession.markerDraft(nextDraftSourceId).orElse(null);
            restoreDraftFields();
            setMarkerMode(MarkerMode.SELECT);
        }
        markers = nextMarkers;
        // Keep the remembered section in the project, but only the active
        // pending proposal may be highlighted or targeted by canvas edits.
        selectedIndex = selectedPendingId == null ? selected : -1;
        selectedProposalId = selectedPendingId;
        canvas.getAccessibleContext().setAccessibleName("Whole slide: " + next.section().sourceName()
                + (selectedPendingId == null
                        ? selected >= 0 ? "; selected accepted section "
                                + (selected + 1) : "; no accepted sections"
                        : "; selected pending proposal"));
        final int nextChannel = Math.min(requestedChannel, next.source().getNChannels());
        final int nextZ = next.source().getZ(), nextT = next.source().getT();
        if (source != null && source.source() == next.source()
                && source.verifiedSource().equals(next.verifiedSource())
                && channel == nextChannel && z == nextZ && t == nextT) {
            canvas.repaint();
            return;
        }
        source = next;
        channel = nextChannel; z = nextZ; t = nextT;
        zoom = 1; panX = panY = 0;
        if (worker != null) worker.cancel(true);
        image = null;
        message = "Loading whole slide…";
        canvas.repaint();
        worker = new SwingWorker<>() {
            @Override protected BufferedImage doInBackground() {
                synchronized (buildLock) {
                    return SectionPreviewPanel.renderRegion(next, nextChannel, nextZ, nextT,
                            this::isCancelled, 0, 0, next.section().sourceWidth(),
                            next.section().sourceHeight(), 1024);
                }
            }
            @Override protected void done() {
                if (worker != this || isCancelled()) return;
                try {
                    image = get();
                    message = "";
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    message = "Preview interrupted";
                } catch (ExecutionException | CancellationException error) {
                    message = "Whole-slide preview unavailable";
                }
                canvas.repaint();
            }
        };
        worker.execute();
    }

    private void clearSource() {
        persistActiveDraft();
        if (worker != null) worker.cancel(true);
        source = null;
        image = null;
        markers = List.of();
        message = "No verified whole-slide source";
        activeDraft = null;
        clearDraftFields();
        draftSourceId = null;
        canvas.repaint();
    }

    static BatchReviewItem sourcePreviewItem(
            final BatchSourceContext context) {
        final var metadata = context.verifiedSource().metadata();
        final int width = metadata.width();
        final int height = metadata.height();
        final BatchSection wholeSlide = new BatchSection(context.id(),
                context.sourceName(), context.sourceName(),
                context.verifiedSource().pixelSha256(), width, height,
                0, 0, width, height,
                List.of(new Point2D(0, 0), new Point2D(width, 0),
                        new Point2D(width, height), new Point2D(0, height)),
                264, BatchReviewStatus.PENDING, "");
        return new BatchReviewItem(context.source(), context.verifiedSource(),
                wholeSlide);
    }

    void setMarkerCompletedListener(
            final BiConsumer<String, List<Point2D>> listener) {
        markerCompleted = java.util.Objects.requireNonNull(listener, "listener");
    }

    void setProposalSelectionListener(final Consumer<String> listener) {
        proposalSelection = java.util.Objects.requireNonNull(listener, "listener");
    }

    void setMarkerEditCompletedListener(
            final BiConsumer<String, List<Point2D>> proposalListener,
            final BiConsumer<String, List<Point2D>> sectionListener) {
        proposalEditCompleted = java.util.Objects.requireNonNull(
                proposalListener, "proposalListener");
        sectionEditCompleted = java.util.Objects.requireNonNull(
                sectionListener, "sectionListener");
    }

    void setSplitLineCompletedListener(
            final BiConsumer<String, List<Point2D>> listener) {
        splitLineCompleted = java.util.Objects.requireNonNull(listener, "listener");
    }

    void setSplitPreview(final List<List<Point2D>> parts) {
        splitPreview = parts == null ? List.of()
                : parts.stream().map(List::copyOf).toList();
        canvas.repaint();
    }

    void setMarkingEnabled(final boolean enabled) {
        markingEnabled = enabled;
        for (final Component component : descendants(getComponent(1))) {
            if ("batchMarkRectangle".equals(component.getName())
                    || "batchMarkPolygon".equals(component.getName())) {
                component.setEnabled(enabled);
            } else if ("batchEditMarker".equals(component.getName())
                    || "batchSplitMarker".equals(component.getName())) {
                component.setEnabled(enabled && selectedMarker() != null);
            } else if ("batchFinishPolygon".equals(component.getName())) {
                component.setEnabled(markingEnabled && markerMode == MarkerMode.POLYGON);
            } else if ("batchCancelMarker".equals(component.getName())) {
                component.setEnabled(activeDraft != null
                        || markingEnabled && markerMode != MarkerMode.SELECT);
            }
        }
        if (!enabled) {
            setMarkerMode(MarkerMode.SELECT);
        }
    }

    void setMarkerMode(final MarkerMode mode) {
        MarkerMode effectiveMode = java.util.Objects.requireNonNull(mode, "mode");
        if (activeDraft != null && effectiveMode != MarkerMode.SELECT
                && !matches(effectiveMode, activeDraft.mode())) {
            effectiveMode = markerModeFor(activeDraft.mode());
        }
        markerMode = effectiveMode;
        polygonCursor = null;
        if (markingHint != null) {
            markingHint.setText(activeDraft == null ? modeGuidance(effectiveMode)
                    : "Unfinished " + draftModeName(activeDraft.mode())
                            + " marker saved for this source; it is not an accepted section. Continue that marker or Cancel mark.");
        }
        for (final Component child : descendants(getComponent(1))) {
            if ("batchMarkRectangle".equals(child.getName())) {
                ((JToggleButton) child).setSelected(effectiveMode == MarkerMode.RECTANGLE);
            } else if ("batchMarkPolygon".equals(child.getName())) {
                ((JToggleButton) child).setSelected(effectiveMode == MarkerMode.POLYGON);
            } else if ("batchFinishPolygon".equals(child.getName())) {
                child.setEnabled(markingEnabled && effectiveMode == MarkerMode.POLYGON);
            } else if ("batchCancelMarker".equals(child.getName())) {
                child.setEnabled(activeDraft != null
                        || markingEnabled && effectiveMode != MarkerMode.SELECT);
            } else if ("batchEditMarker".equals(child.getName())
                    || "batchSplitMarker".equals(child.getName())) {
                child.setEnabled(markingEnabled && selectedMarker() != null);
            }
        }
        canvas.repaint();
    }

    private static List<Component> descendants(final Component root) {
        final List<Component> result = new ArrayList<>();
        if (root instanceof Container container) {
            for (final Component child : container.getComponents()) {
                result.add(child);
                result.addAll(descendants(child));
            }
        }
        return result;
    }

    void cancelMarking() {
        final String sourceId = draftSourceId;
        activeDraft = null;
        clearDraftFields();
        if (draftSession != null && sourceId != null) {
            draftSession.setMarkerDraft(sourceId, null);
        }
        setMarkerMode(MarkerMode.SELECT);
    }

    private static boolean matches(
            final MarkerMode markerMode,
            final MarkerDraft.Mode draftMode) {
        return markerMode == MarkerMode.RECTANGLE
                && draftMode == MarkerDraft.Mode.RECTANGLE
                || markerMode == MarkerMode.POLYGON
                        && draftMode == MarkerDraft.Mode.POLYGON;
    }

    private static MarkerMode markerModeFor(final MarkerDraft.Mode mode) {
        return mode == MarkerDraft.Mode.RECTANGLE
                ? MarkerMode.RECTANGLE : MarkerMode.POLYGON;
    }

    private static String draftModeName(final MarkerDraft.Mode mode) {
        return mode == MarkerDraft.Mode.RECTANGLE ? "rectangle" : "polygon";
    }

    private void clearDraftFields() {
        polygonDraft.clear();
        rectangleAnchor = null;
        rectangleCurrent = null;
        rectangleViewAnchor = null;
        polygonCursor = null;
    }

    private void restoreDraftFields() {
        clearDraftFields();
        if (activeDraft == null) return;
        if (activeDraft.mode() == MarkerDraft.Mode.POLYGON) {
            polygonDraft.addAll(activeDraft.points());
        } else {
            rectangleAnchor = activeDraft.points().get(0);
            rectangleCurrent = activeDraft.points().get(1);
        }
    }

    private void persistActiveDraft() {
        if (draftSession != null && draftSourceId != null
                && activeDraft != null) {
            draftSession.setMarkerDraft(draftSourceId, activeDraft);
        }
    }

    private void updateActiveDraft(final boolean persist) {
        if (draftSourceId == null) return;
        if (markerMode == MarkerMode.RECTANGLE && rectangleAnchor != null
                && rectangleCurrent != null) {
            activeDraft = MarkerDraft.rectangle(draftSourceId,
                    rectangleAnchor, rectangleCurrent);
        } else if (markerMode == MarkerMode.POLYGON && !polygonDraft.isEmpty()) {
            activeDraft = MarkerDraft.polygon(draftSourceId, polygonDraft);
        }
        if (persist) persistActiveDraft();
        updateDraftControlsAndHint();
    }

    private void updateDraftControlsAndHint() {
        if (markingHint != null) {
            markingHint.setText(activeDraft == null ? modeGuidance(markerMode)
                    : "Unfinished "
                        + draftModeName(activeDraft.mode())
                        + " marker saved for this source; it is not an accepted section. Continue that marker or Cancel mark.");
            for (final Component child : descendants(getComponent(1))) {
                if ("batchCancelMarker".equals(child.getName())) {
                    child.setEnabled(activeDraft != null
                            || markingEnabled && markerMode != MarkerMode.SELECT);
                }
            }
        }
    }

    private static String modeGuidance(final MarkerMode mode) {
        return switch (mode) {
            case SELECT -> "Section markers define review-crop bounds; anatomical ROIs are drawn inside section review.";
            case RECTANGLE -> "Drag a rectangle over one tissue section.";
            case POLYGON -> "Click corners; Finish polygon to end.";
            case EDIT -> "Drag to move the selected section-crop marker; anatomical ROIs stay separate.";
            case SPLIT -> "Drag a split line across the crop marker; inspect both pieces.";
        };
    }

    private void finishPolygon() {
        if (markerMode != MarkerMode.POLYGON || polygonDraft.size() < 3 || source == null) {
            return;
        }
        emitMarker(List.copyOf(polygonDraft));
    }

    private void emitMarker(final List<Point2D> vertices) {
        if (source == null) {
            return;
        }
        final String sourceSectionId = source.section().id();
        markerCompleted.accept(sourceSectionId, vertices);
        final String completedSourceId = draftSourceId;
        activeDraft = null;
        clearDraftFields();
        if (draftSession != null && completedSourceId != null) {
            draftSession.setMarkerDraft(completedSourceId, null);
        }
        updateDraftControlsAndHint();
        canvas.repaint();
    }

    private Marker selectedMarker() {
        return markers.stream().filter(marker -> marker.proposal()
                ? marker.id().equals(selectedProposalId)
                : marker.index() == selectedIndex).findFirst().orElse(null);
    }

    private void chooseMarker(final Marker marker) {
        if (marker == null) return;
        if (marker.proposal()) proposalSelection.accept(marker.id());
        else selection.accept(marker.index());
    }

    private static List<Point2D> translatedVertices(
            final List<Point2D> vertices,
            final double requestedX,
            final double requestedY,
            final int width,
            final int height) {
        final double minimumX = vertices.stream().mapToDouble(Point2D::x)
                .min().orElseThrow();
        final double minimumY = vertices.stream().mapToDouble(Point2D::y)
                .min().orElseThrow();
        final double maximumX = vertices.stream().mapToDouble(Point2D::x)
                .max().orElseThrow();
        final double maximumY = vertices.stream().mapToDouble(Point2D::y)
                .max().orElseThrow();
        final double dx = Math.max(-minimumX,
                Math.min(width - maximumX, requestedX));
        final double dy = Math.max(-minimumY,
                Math.min(height - maximumY, requestedY));
        return vertices.stream().map(point -> new Point2D(
                point.x() + dx, point.y() + dy)).toList();
    }

    private Point2D sourcePoint(final Point point) {
        if (image == null || source == null) {
            return null;
        }
        try {
            final java.awt.geom.Point2D.Double inverse =
                    new java.awt.geom.Point2D.Double();
            canvas.mapping().inverseTransform(new java.awt.geom.Point2D.Double(
                    point.x, point.y), inverse);
            return new Point2D(Math.max(0, Math.min(source.section().sourceWidth(), inverse.x)),
                    Math.max(0, Math.min(source.section().sourceHeight(), inverse.y)));
        } catch (java.awt.geom.NoninvertibleTransformException error) {
            return null;
        }
    }

    @Override public void removeNotify() {
        if (worker != null) worker.cancel(true);
        source = null;
        super.removeNotify();
    }

    static List<Marker> markersFor(final List<BatchReviewItem> items, final BatchReviewItem selected) {
        final List<Marker> result = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            // Runtime identity distinguishes separate sources even when their pixels happen to match.
            if (items.get(i).source() == selected.source()) {
                final var section = items.get(i).section();
                result.add(marker(i, section.id(), false, "S" + (i + 1),
                        section.name(), section.markerVertices()));
            }
        }
        return List.copyOf(result);
    }

    private static List<Marker> markersForProject(
            final List<BatchReviewItem> items,
            final List<SlideSectionProposal> proposals,
            final String sourceId) {
        final List<Marker> result = new ArrayList<>();
        int acceptedOrder = 0;
        for (int index = 0; index < items.size(); index++) {
            final BatchReviewItem item = items.get(index);
            if (!BatchSourceContext.stableId(item.section().sourceName(),
                    item.verifiedSource()).equals(sourceId)) continue;
            result.add(marker(index, item.section().id(), false,
                    "S" + (++acceptedOrder), item.section().name(),
                    item.section().markerVertices()));
        }
        int pendingOrder = 0;
        for (int index = 0; index < proposals.size(); index++) {
            final SlideSectionProposal proposal = proposals.get(index);
            if (!proposal.sourceId().equals(sourceId)) continue;
            result.add(marker(-(index + 1), proposal.id(), true,
                    "P" + (++pendingOrder), proposal.name(),
                    proposal.markerVertices()));
        }
        return List.copyOf(result);
    }

    private static Marker marker(
            final int index,
            final String id,
            final boolean proposal,
            final String displayLabel,
            final String name,
            final List<Point2D> vertices) {
        final Path2D.Double path = new Path2D.Double();
        path.moveTo(vertices.get(0).x(), vertices.get(0).y());
        double twiceArea = 0;
        for (int vertex = 0; vertex < vertices.size(); vertex++) {
            final Point2D point = vertices.get(vertex);
            final Point2D following = vertices.get((vertex + 1) % vertices.size());
            if (vertex > 0) path.lineTo(point.x(), point.y());
            twiceArea += point.x() * following.y() - following.x() * point.y();
        }
        path.closePath();
        return new Marker(index, id, proposal, displayLabel, name, path,
                Math.abs(twiceArea) / 2, List.copyOf(vertices));
    }

    static int hitTest(final List<Marker> markers, final double sourceX, final double sourceY) {
        Marker best = null;
        for (Marker marker : markers) {
            if (marker.path().contains(sourceX, sourceY)
                    && (best == null || marker.area() < best.area()
                    || (marker.area() == best.area() && marker.order() < best.order()))) best = marker;
        }
        return best == null ? -1 : best.index();
    }

    /** Image boundaries are at -0.5 and size-0.5; source pixel centers map independently per axis. */
    static AffineTransform sourceToView(int sourceWidth, int sourceHeight,
            int previewWidth, int previewHeight, int viewWidth, int viewHeight,
            double zoom, double panX, double panY) {
        final double fit = Math.max(0.001, Math.min((viewWidth - 8.0) / previewWidth,
                (viewHeight - 8.0) / previewHeight)) * zoom;
        final double width = previewWidth * fit, height = previewHeight * fit;
        final AffineTransform transform = new AffineTransform();
        transform.translate((viewWidth - width) / 2 + panX, (viewHeight - height) / 2 + panY);
        transform.scale(width / sourceWidth, height / sourceHeight);
        transform.translate(0.5, 0.5);
        return transform;
    }

    record Marker(int index, String id, boolean proposal, String displayLabel,
            String name, Path2D.Double path, double area,
            List<Point2D> vertices) {
        int order() { return proposal ? 1_000_000 - index : index; }
    }

    private final class Canvas extends JPanel {
        private Point dragStart;
        private double startX, startY;
        private boolean dragged;
        private Marker editedMarker;
        private Point2D editAnchor;
        private Point editViewAnchor;
        private List<Point2D> editDraft = List.of();
        private Marker splitMarker;
        private Point2D splitStart;
        private Point2D splitEnd;
        private Point splitViewAnchor;
        Canvas() {
            setName("batchWholeSlideCanvas");
            setBackground(Color.DARK_GRAY);
            setFocusable(true);
            setToolTipText("Select a numbered section; drag to pan after zooming");
            final MouseAdapter mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    dragged = false;
                    if (markerMode == MarkerMode.RECTANGLE) {
                        final Point2D pressed = sourcePoint(event.getPoint());
                        if (activeDraft == null) {
                            rectangleAnchor = pressed;
                            rectangleCurrent = pressed;
                            updateActiveDraft(true);
                        }
                        if (rectangleAnchor != null) {
                            rectangleViewAnchor = event.getPoint();
                        }
                        requestFocusInWindow();
                    } else if (markerMode == MarkerMode.SELECT) {
                        dragStart = event.getPoint();
                        startX = panX;
                        startY = panY;
                    } else if (markerMode == MarkerMode.EDIT) {
                        final Marker hit = markerAt(event.getPoint());
                        editedMarker = selectedMarker();
                        if (editedMarker != null && hit != null
                                && editedMarker.id().equals(hit.id())) {
                            editAnchor = sourcePoint(event.getPoint());
                            editViewAnchor = event.getPoint();
                            editDraft = editedMarker.vertices();
                        } else {
                            chooseMarker(hit);
                            editedMarker = null;
                        }
                    } else if (markerMode == MarkerMode.SPLIT) {
                        splitMarker = selectedMarker();
                        splitStart = sourcePoint(event.getPoint());
                        splitEnd = splitStart;
                        splitViewAnchor = event.getPoint();
                    }
                }
                @Override public void mouseDragged(MouseEvent event) {
                    if (markerMode == MarkerMode.RECTANGLE && rectangleAnchor != null) {
                        rectangleCurrent = sourcePoint(event.getPoint());
                        updateActiveDraft(false);
                        dragged = rectangleViewAnchor != null
                                && event.getPoint().distance(rectangleViewAnchor) > 3;
                        repaint();
                    } else if (markerMode == MarkerMode.POLYGON) {
                        polygonCursor = sourcePoint(event.getPoint());
                        repaint();
                    } else if (markerMode == MarkerMode.EDIT
                            && editedMarker != null && editAnchor != null) {
                        final Point2D current = sourcePoint(event.getPoint());
                        if (current != null) {
                            editDraft = translatedVertices(editedMarker.vertices(),
                                    current.x() - editAnchor.x(),
                                    current.y() - editAnchor.y(),
                                    source.section().sourceWidth(),
                                    source.section().sourceHeight());
                            dragged = editViewAnchor != null
                                    && event.getPoint().distance(editViewAnchor) > 3;
                        }
                        repaint();
                    } else if (markerMode == MarkerMode.SPLIT
                            && splitMarker != null && splitStart != null) {
                        splitEnd = sourcePoint(event.getPoint());
                        dragged = true;
                        repaint();
                    } else if (dragStart != null && event.getPoint().distance(dragStart) > 3) {
                        dragged = true;
                    }
                    if (markerMode == MarkerMode.SELECT && dragged && zoom > 1) {
                        panX = startX + event.getX() - dragStart.x;
                        panY = startY + event.getY() - dragStart.y;
                        repaint();
                    }
                }
                @Override public void mouseReleased(MouseEvent event) {
                    if (markerMode == MarkerMode.RECTANGLE) {
                        rectangleCurrent = sourcePoint(event.getPoint());
                        if (rectangleAnchor != null && rectangleCurrent != null
                                && rectangleViewAnchor != null
                                && event.getPoint().distance(rectangleViewAnchor) > 3) {
                            emitMarker(rectangleVertices(rectangleAnchor,
                                    rectangleCurrent));
                        } else {
                            updateActiveDraft(true);
                        }
                        rectangleViewAnchor = null;
                        repaint();
                    } else if (markerMode == MarkerMode.EDIT) {
                        // Motion events can be coalesced. Commit the actual
                        // release position, even when no preview event arrived.
                        final Point2D released = sourcePoint(event.getPoint());
                        if (editedMarker != null && editAnchor != null
                                && editViewAnchor != null && released != null
                                && event.getPoint().distance(editViewAnchor) > 3) {
                            final List<Point2D> completed = translatedVertices(
                                    editedMarker.vertices(),
                                    released.x() - editAnchor.x(),
                                    released.y() - editAnchor.y(),
                                    source.section().sourceWidth(),
                                    source.section().sourceHeight());
                            if (editedMarker.proposal()) {
                                proposalEditCompleted.accept(editedMarker.id(), completed);
                            } else {
                                sectionEditCompleted.accept(editedMarker.id(), completed);
                            }
                        } else if (!dragged) {
                            chooseMarker(markerAt(event.getPoint()));
                        }
                        editedMarker = null;
                        editAnchor = null;
                        editViewAnchor = null;
                        editDraft = List.of();
                        repaint();
                    } else if (markerMode == MarkerMode.SPLIT) {
                        splitEnd = sourcePoint(event.getPoint());
                        if (splitMarker != null && splitStart != null
                                && splitEnd != null && splitViewAnchor != null
                                && event.getPoint().distance(splitViewAnchor) > 3) {
                            splitLineCompleted.accept(splitMarker.id(),
                                    List.of(splitStart, splitEnd));
                        }
                        splitMarker = null;
                        splitStart = null;
                        splitEnd = null;
                        splitViewAnchor = null;
                        repaint();
                    } else if (markerMode == MarkerMode.SELECT && !dragged) {
                        chooseMarker(markerAt(event.getPoint()));
                    }
                    dragStart = null;
                }
                @Override public void mouseClicked(MouseEvent event) {
                    if (markerMode != MarkerMode.POLYGON) {
                        return;
                    }
                    if (event.getClickCount() >= 2) {
                        finishPolygon();
                        return;
                    }
                    final Point2D point = sourcePoint(event.getPoint());
                    if (point != null) {
                        polygonDraft.add(point);
                        polygonCursor = point;
                        updateActiveDraft(true);
                        repaint();
                    }
                }
                @Override public void mouseMoved(MouseEvent event) {
                    if (markerMode == MarkerMode.POLYGON) {
                        polygonCursor = sourcePoint(event.getPoint());
                        repaint();
                    }
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addKeyListener(new KeyAdapter() {
                @Override public void keyPressed(final KeyEvent event) {
                    if (event.getKeyCode() == KeyEvent.VK_ENTER) {
                        finishPolygon();
                    } else if (event.getKeyCode() == KeyEvent.VK_ESCAPE) {
                        cancelMarking();
                    }
                }
            });
        }
        private AffineTransform mapping() {
            return sourceToView(source.section().sourceWidth(), source.section().sourceHeight(),
                    image.getWidth(), image.getHeight(), getWidth(), getHeight(), zoom, panX, panY);
        }
        private int hitAt(Point point) {
            final Marker marker = markerAt(point);
            return marker == null ? -1 : marker.index();
        }
        private Marker markerAt(Point point) {
            if (image == null) return null;
            try {
                final java.awt.geom.Point2D sourcePoint = mapping()
                        .inverseTransform(point, null);
                Marker best = null;
                for (final Marker marker : markers) {
                    if (marker.path().contains(sourcePoint.getX(),
                            sourcePoint.getY())
                            && (best == null || marker.area() < best.area()
                            || marker.area() == best.area()
                                    && marker.order() < best.order())) {
                        best = marker;
                    }
                }
                return best;
            } catch (java.awt.geom.NoninvertibleTransformException error) { return null; }
        }
        @Override public String getToolTipText(MouseEvent event) {
            if (markerMode == MarkerMode.RECTANGLE) return "Drag a rectangle around one tissue section";
            if (markerMode == MarkerMode.POLYGON) return "Click polygon corners, then double-click or Finish polygon";
            final Marker hit = markerAt(event.getPoint());
            if (hit != null) return hit.displayLabel() + ". " + hit.name()
                    + (hit.proposal() ? " • pending proposal" : " • accepted section");
            if (markerMode == MarkerMode.EDIT) return "Drag the selected marker to move its bounds";
            if (markerMode == MarkerMode.SPLIT) return "Drag a split line across the selected marker";
            return source == null ? "Whole slide" : source.section().sourceName()
                    + " • channel " + channel + ", Z " + z + ", T " + t + " • display-only contrast";
        }
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            final Graphics2D g = (Graphics2D) graphics.create();
            try {
                if (image == null) { g.setColor(Color.WHITE); g.drawString(message, 8, getHeight() / 2); return; }
                final AffineTransform sourceMapping = mapping();
                final AffineTransform pixels = new AffineTransform(sourceMapping);
                pixels.translate(-0.5, -0.5);
                pixels.scale(source.section().sourceWidth() / (double) image.getWidth(),
                        source.section().sourceHeight() / (double) image.getHeight());
                g.drawImage(image, pixels, null);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                final java.util.List<Rectangle> labels = new java.util.ArrayList<>();
                for (Marker marker : markers) if (!isSelected(marker)) drawMarker(g, sourceMapping, marker, false, labels);
                for (Marker marker : markers) if (isSelected(marker)) drawMarker(g, sourceMapping, marker, true, labels);
                drawDraftMarker(g, sourceMapping);
            } finally { g.dispose(); }
        }
        private void drawMarker(Graphics2D g, AffineTransform transform, Marker marker, boolean selected, java.util.List<Rectangle> labels) {
            final Shape outline = transform.createTransformedShape(marker.path());
            g.setStroke(new BasicStroke(selected ? 5 : 3));
            g.setColor(Color.BLACK); g.draw(outline);
            g.setStroke(new BasicStroke(selected ? 3 : 1.5f));
            g.setColor(selected ? Color.YELLOW
                    : marker.proposal() ? new Color(255, 170, 60) : Color.CYAN);
            g.draw(outline);
            final var bounds = outline.getBounds2D();
            final String label = marker.displayLabel();
            final int width = g.getFontMetrics().stringWidth(label) + 10;
            final int x = Math.max(2, Math.min(getWidth() - width - 2, (int) bounds.getCenterX() - width / 2));
            Rectangle badge = new Rectangle(x, Math.max(2, Math.min(getHeight() - 22, (int) bounds.getCenterY() - 10)), width, 20);
            for (int attempt = 0; attempt < markers.size() && intersectsLabel(badge, labels); attempt++) {
                final int offset = ((attempt / 2) + 1) * 22 * (attempt % 2 == 0 ? 1 : -1);
                badge.y = Math.max(2, Math.min(getHeight() - 22, (int) bounds.getCenterY() - 10 + offset));
            }
            labels.add(new Rectangle(badge));
            g.setColor(Color.BLACK); g.fillRoundRect(badge.x, badge.y, badge.width, badge.height, 6, 6);
            g.setColor(selected ? Color.YELLOW : marker.proposal()
                    ? new Color(255, 205, 140) : Color.WHITE);
            g.drawString(label, badge.x + 5, badge.y + 14);
        }

        private boolean isSelected(final Marker marker) {
            return marker.proposal()
                    ? marker.id().equals(selectedProposalId)
                    : marker.index() == selectedIndex;
        }

        private boolean intersectsLabel(final Rectangle badge, final java.util.List<Rectangle> labels) {
            return labels.stream().anyMatch(badge::intersects);
        }

        private void drawDraftMarker(final Graphics2D graphics,
                final AffineTransform sourceMapping) {
            final Path2D.Double path = new Path2D.Double();
            if (activeDraft != null && activeDraft.mode()
                    == MarkerDraft.Mode.RECTANGLE) {
                for (final Point2D point : rectangleVertices(
                        activeDraft.points().get(0),
                        activeDraft.points().get(1))) {
                    if (path.getCurrentPoint() == null) {
                        path.moveTo(point.x(), point.y());
                    } else {
                        path.lineTo(point.x(), point.y());
                    }
                }
                path.closePath();
            } else if (activeDraft != null && activeDraft.mode()
                    == MarkerDraft.Mode.POLYGON) {
                path.moveTo(activeDraft.points().get(0).x(),
                        activeDraft.points().get(0).y());
                for (int index = 1; index < activeDraft.points().size(); index++) {
                    path.lineTo(activeDraft.points().get(index).x(),
                            activeDraft.points().get(index).y());
                }
                if (markerMode == MarkerMode.POLYGON && polygonCursor != null) {
                    path.lineTo(polygonCursor.x(), polygonCursor.y());
                }
            } else if (markerMode == MarkerMode.RECTANGLE
                    && rectangleAnchor != null && rectangleCurrent != null) {
                for (final Point2D point : rectangleVertices(
                        rectangleAnchor, rectangleCurrent)) {
                    if (path.getCurrentPoint() == null) {
                        path.moveTo(point.x(), point.y());
                    } else {
                        path.lineTo(point.x(), point.y());
                    }
                }
                path.closePath();
            } else if (markerMode == MarkerMode.POLYGON && !polygonDraft.isEmpty()) {
                path.moveTo(polygonDraft.get(0).x(), polygonDraft.get(0).y());
                for (int index = 1; index < polygonDraft.size(); index++) {
                    path.lineTo(polygonDraft.get(index).x(), polygonDraft.get(index).y());
                }
                if (polygonCursor != null) {
                    path.lineTo(polygonCursor.x(), polygonCursor.y());
                }
            } else if (markerMode == MarkerMode.EDIT && !editDraft.isEmpty()) {
                addPolygonPath(path, editDraft);
            } else if (markerMode == MarkerMode.SPLIT
                    && splitStart != null && splitEnd != null) {
                path.moveTo(splitStart.x(), splitStart.y());
                path.lineTo(splitEnd.x(), splitEnd.y());
            } else {
                path.reset();
            }
            if (!path.getPathIterator(null).isDone()) {
                graphics.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND,
                        BasicStroke.JOIN_ROUND, 1, new float[] {7, 5}, 0));
                graphics.setColor(markerMode == MarkerMode.SPLIT
                        ? new Color(80, 220, 255) : Color.WHITE);
                graphics.draw(sourceMapping.createTransformedShape(path));
            }
            for (int index = 0; index < splitPreview.size(); index++) {
                final Path2D.Double previewPath = new Path2D.Double();
                addPolygonPath(previewPath, splitPreview.get(index));
                graphics.setStroke(new BasicStroke(3.0f));
                graphics.setColor(index == 0 ? Color.GREEN : Color.ORANGE);
                graphics.draw(sourceMapping.createTransformedShape(previewPath));
            }
        }

        private void addPolygonPath(
                final Path2D.Double path,
                final List<Point2D> vertices) {
            if (vertices.isEmpty()) return;
            path.moveTo(vertices.get(0).x(), vertices.get(0).y());
            for (int index = 1; index < vertices.size(); index++) {
                path.lineTo(vertices.get(index).x(), vertices.get(index).y());
            }
            path.closePath();
        }
    }

    static List<Point2D> rectangleVertices(
            final Point2D first,
            final Point2D second) {
        final double minimumX = Math.min(first.x(), second.x());
        final double minimumY = Math.min(first.y(), second.y());
        final double maximumX = Math.max(first.x(), second.x());
        final double maximumY = Math.max(first.y(), second.y());
        return List.of(new Point2D(minimumX, minimumY),
                new Point2D(maximumX, minimumY),
                new Point2D(maximumX, maximumY),
                new Point2D(minimumX, maximumY));
    }
}
