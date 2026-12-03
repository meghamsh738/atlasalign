package org.atlasalign.plugin.review;

import ij.gui.Roi;
import ij.gui.ShapeRoi;
import ij.plugin.frame.RoiManager;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JRadioButton;
import javax.swing.JSeparator;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.atlasalign.application.roi.ReviewerRoi;
import org.atlasalign.application.roi.ReviewerRoiGuideLink;
import org.atlasalign.application.roi.ReviewerRoiPart;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.ReviewerRoiVertex;
import org.atlasalign.application.roi.ReviewerRoiVertexReducer;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;
import org.atlasalign.plugin.export.ExportCancellationToken;
import org.atlasalign.plugin.export.ExportCancelledException;
import org.atlasalign.plugin.export.ManualRoiExportService;

/**
 * Fiji-style exact manual ROI editor. All geometry is stored in immutable
 * level-0 source coordinates and is deliberately independent of atlas-plane
 * or warp revisions.
 */
final class ManualRoiEditorPanel extends JPanel {

    private static final PointCountChoice[] POINT_COUNT_CHOICES = {
        new PointCountChoice("Auto", 0),
        new PointCountChoice("4", 4),
        new PointCountChoice("6", 6),
        new PointCountChoice("8", 8),
        new PointCountChoice("12", 12),
        new PointCountChoice("16", 16),
        new PointCountChoice("24", 24),
        new PointCountChoice("32", 32),
        new PointCountChoice("48", 48),
        new PointCountChoice("64", 64)
    };

    private enum CutShapeChoice {
        RECTANGLE("Rectangle", ManualRoiTrimMode.CUT_RECTANGLE),
        POLYGON("Polygon", ManualRoiTrimMode.CUT_POLYGON),
        FREEHAND("Freehand", ManualRoiTrimMode.CUT_FREEHAND);

        private final String label;
        private final ManualRoiTrimMode mode;

        CutShapeChoice(final String label, final ManualRoiTrimMode mode) {
            this.label = label;
            this.mode = mode;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final ReviewerRoiSession session;
    private final PreviewMapping mapping;
    private final ReviewCanvas canvas;
    private final Optional<ManualRoiExportService> exportService;
    private final String sourceName;
    private final Supplier<ReviewerRoiSide> defaultSide;
    private final DefaultListModel<ReviewerRoi> roiModel =
            new DefaultListModel<>();
    private final DefaultListModel<ReviewerRoi> simpleRoiModel =
            new DefaultListModel<>();
    private final JList<ReviewerRoi> simpleRoiList = new JList<>(
            simpleRoiModel);
    private final JList<ReviewerRoi> roiList = new JList<>(roiModel) {
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
    };
    private final JTextField roiName = new JTextField("ROI 1", 14) {
        @Override public void scrollRectToVisible(final java.awt.Rectangle rectangle) {
            if (isFocusOwner()) super.scrollRectToVisible(rectangle);
        }
    };
    private final JComboBox<ReviewerRoiSide> roiSide =
            new JComboBox<>(ReviewerRoiSide.values());
    private final JCheckBox automaticRoiNames = new JCheckBox(
            "Automatic names for new ROIs", true);
    private final JLabel suggestedRoiName = new JLabel(" ");
    private final JPanel quickRegionButtons = new JPanel(
            new FlowLayout(FlowLayout.LEADING, 4, 2));
    private final JButton useDefaults = new JButton("Use these as defaults");
    private final JButton resetDefaults = new JButton("Reset saved defaults");
    private final ReviewDefaultsPreferences defaultsPreferences;
    private ReviewDefaultsPreferences.Snapshot savedDefaults;
    private final JComboBox<PointCountChoice> guideVertices =
            new JComboBox<>(POINT_COUNT_CHOICES);
    private final JComboBox<PointCountChoice> selectedVertices =
            new JComboBox<>(POINT_COUNT_CHOICES);
    private final JLabel selectedVertexCount = new JLabel(
            "Select an ROI to edit its points");
    private final JButton applyVertexCount = new JButton("Simplify outline");
    private final JCheckBox visible = new JCheckBox("Show on image", true);
    private final JCheckBox selectedForExport = new JCheckBox(
            "Include in export", true);
    private final JCheckBox preview = new JCheckBox("Preview export mask");
    private final JCheckBox includeUnion = new JCheckBox(
            "Export combined mask", true);
    private final JTextArea selectedGuide = text(
            "Choose one atlas guide above, or draw without one");
    private final JTextArea roiReviewStatus = text("");
    private final JTextArea status = text("Draw one or more named ROIs");
    private final JButton convertGuide = new JButton("Create from guide");
    private final JButton finish = new JButton("Finish outline");
    private final JButton cancel = new JButton("Cancel drawing");
    private final JButton undo = new JButton("ROI Undo");
    private final JButton redo = new JButton("ROI Redo");
    private final JButton export = new JButton("Export selected ROIs…");
    private final JButton cancelExportButton = new JButton("Cancel export");
    private final JPanel selectionControls = new JPanel(new BorderLayout(4, 4));
    private final JTextArea selectionContext = text("No ROI selected");
    private final JButton rename = new JButton("Rename");
    private final JButton duplicate = new JButton("Duplicate");
    private final JButton delete = new JButton("Delete ROI");
    private final JRadioButton removePiecesTool = new JRadioButton(
            "Remove selected pieces");
    private final JRadioButton cutAreaTool = new JRadioButton(
            "Cut out area");
    private final ButtonGroup trimToolGroup = new ButtonGroup();
    private final JComboBox<CutShapeChoice> cutShape = new JComboBox<>(
            CutShapeChoice.values());
    private final JButton previewSelectedPieces = new JButton(
            "Preview selected dots");
    private final JButton finishCutDraft = new JButton("Preview cut area");
    private final JButton applyTrim = new JButton("Apply trim");
    private final JButton cancelTrim = new JButton("Cancel trim");
    private final JButton trimHelp = new JButton("Show me");
    private ReviewController imageScopeController;
    private ReviewViewModel model;
    private ReviewerRoiSession.TrimPreview trimPreview;
    private boolean updating;
    private boolean selectingList;
    private boolean selectingSimpleList;
    private boolean active;
    private boolean displayGeometryBlocked;
    private boolean exportRunning;
    private boolean closed;
    private long exportGeneration;
    private SwingWorker<ManualRoiExportService.Result, String> exportWorker;
    private ExportCancellationToken exportCancellation;
    private long importGeneration;
    private SwingWorker<List<ReviewerRoiSession.CompletedImport>, Void> importWorker;
    private java.util.concurrent.atomic.AtomicBoolean importCancellation;
    private final javax.swing.JProgressBar importProgress = new javax.swing.JProgressBar(0, 100);
    private final JButton cancelImport = new JButton("Cancel import");
    private final JPanel importStatus = new JPanel(new BorderLayout(4, 0));
    private final JButton simplePlaceRegion = new JButton("Place region");
    private final JButton simpleRotateCounterClockwise = new JButton(
            "Rotate −5°");
    private final JButton simpleRotateClockwise = new JButton("Rotate +5°");
    private final JButton simpleShrink = new JButton("Smaller");
    private final JButton simpleEnlarge = new JButton("Larger");
    private final JButton simpleUndo = new JButton("ROI Undo");
    private final JButton simpleRedo = new JButton("ROI Redo");
    private final JCheckBox simplePreviewMask = new JCheckBox(
            "Preview mask");
    private final JCheckBox simpleSelectedForExport = new JCheckBox(
            "Include in export");
    private final JCheckBox simpleIncludeUnion = new JCheckBox(
            "Combined mask (2+ ROIs)", true);
    private final JButton simpleExport = new JButton(
            "Export ROI crops…");
    private final JLabel simpleRegionSummary = new JLabel(" ");
    private final JTextArea simpleStatus = text(
            "Choose a verified atlas region, then place it on the image.");
    private final JTextArea simpleExportHelp = text(
            "Export opens channel and pinned Z/T choices. Each included ROI has an original-pixel crop, exact mask, masked crop and Fiji ROI. Full-size masks are in Atlas-region export.");
    private JPanel simpleControls;

    ManualRoiEditorPanel(
            final ReviewerRoiSession session,
            final PreviewMapping mapping,
            final ReviewCanvas canvas,
            final Optional<ManualRoiExportService> exportService,
            final String sourceName,
            final Supplier<ReviewerRoiSide> defaultSide) {
        this(session, mapping, canvas, exportService, sourceName, defaultSide,
                ReviewDefaultsPreferences.user());
    }

    ManualRoiEditorPanel(
            final ReviewerRoiSession session,
            final PreviewMapping mapping,
            final ReviewCanvas canvas,
            final Optional<ManualRoiExportService> exportService,
            final String sourceName,
            final Supplier<ReviewerRoiSide> defaultSide,
            final ReviewDefaultsPreferences defaultsPreferences) {
        super(new BorderLayout(0, 6));
        setAlignmentX(Component.LEFT_ALIGNMENT);
        this.session = Objects.requireNonNull(session, "session");
        this.mapping = Objects.requireNonNull(mapping, "mapping");
        this.canvas = Objects.requireNonNull(canvas, "canvas");
        this.exportService = Objects.requireNonNull(
                exportService, "exportService");
        this.sourceName = Objects.requireNonNull(sourceName, "sourceName");
        this.defaultSide = Objects.requireNonNull(defaultSide, "defaultSide");
        this.defaultsPreferences = Objects.requireNonNull(
                defaultsPreferences, "defaultsPreferences");
        savedDefaults = this.defaultsPreferences.load();
        if (mapping.sourceWidth() != session.snapshot().sourceWidth()
                || mapping.sourceHeight()
                != session.snapshot().sourceHeight()) {
            throw new IllegalArgumentException(
                    "Manual ROI session and preview mapping must match");
        }
        buildUi();
        wireCanvas();
        session.addListener(this::sessionChanged);
        refresh();
    }

    void setImageScopeController(final ReviewController controller) {
        imageScopeController = Objects.requireNonNull(controller, "controller");
        controller.bindRoiSnapshots(session::snapshot);
        controller.bindManualExportOptions(this::includeCombinedUnion);
        controller.bindManualExportSource(sourceName,
                exportService.flatMap(ManualRoiExportService::parentSourceContext));
        applyRememberedEditorDefaults();
        refreshQuickRegionButtons();
        refreshSuggestedRoiName();
        refreshExportReadiness();
    }

    ReviewerRoiSession session() {
        return session;
    }

    JComponent simpleRegionControls() {
        if (simpleControls == null) {
            simpleControls = buildSimpleRegionControls();
        }
        refreshSimpleRegionControls();
        return simpleControls;
    }

    private Runnable refreshCompactReview = () -> {};

    void setDisplayGeometryBlocked(final boolean blocked) {
        displayGeometryBlocked = blocked;
        refreshExportReadiness();
        refreshSimpleRegionControls();
    }

    boolean exportReady() {
        return !displayGeometryBlocked && !exportRunning
                && exportService.isPresent()
                && !session.snapshot().exportableRois().isEmpty();
    }

    boolean exportRunning() { return exportRunning; }

    boolean includeCombinedUnion() { return includeUnion.isSelected(); }

    void refreshExportReadiness() {
        export.setEnabled(exportReady());
        useDefaults.setEnabled(!displayGeometryBlocked && !exportRunning
                && imageScopeController != null);
        resetDefaults.setEnabled(!displayGeometryBlocked && !exportRunning
                && imageScopeController != null);
        updateCancelExportButton();
        refreshCompactReview.run();
        refreshSimpleRegionControls();
    }

    JPanel compactReviewPanel(final Runnable returnToEditor,
            final Runnable openAdvancedAtlasExport) {
        final JTextArea explanation = text(
                "Check each named ROI against the tissue before export. "
                + "Finished means a closed outline, not reviewed anatomy. "
                + "Excluded holes stay outside the exported mask.");
        explanation.setRows(4);
        final JTextArea summary = text("");
        summary.setName("manualRoiExportSummary");
        summary.setRows(3);
        final JButton edit = new JButton("Draw ROIs");
        edit.addActionListener(event -> returnToEditor.run());
        final JButton exportButton = new JButton("Export selected ROIs…");
        exportButton.setName("manualRoiReviewExport");
        exportButton.setVisible(false); // The persistent workflow footer owns export.
        final JButton advanced = new JButton("Advanced atlas-region export…");
        advanced.addActionListener(event -> openAdvancedAtlasExport.run());
        advanced.setEnabled(exportService.isPresent());
        final JPanel result = section("Review & exact ROI export",
                explanation, summary, edit, exportButton,
                new JSeparator(), advanced);
        exportButton.addActionListener(event -> exportSelected(result));
        final Runnable refreshSummary = () -> {
            final var snapshot = session.snapshot();
            final int count = snapshot.exportableRois().size();
            summary.setText(count == 0
                    ? "No finished ROIs selected. Use Draw ROIs to create or import anatomical outlines. Section markers only define the crop."
                    : count + " finished ROI(s) selected for exact export");
            edit.setText(snapshot.rois().isEmpty() ? "Draw ROIs" : "Edit drawn ROIs");
            exportButton.setEnabled(exportReady());
            advanced.setEnabled(!displayGeometryBlocked && !exportRunning && exportService.isPresent());
        };
        refreshCompactReview = refreshSummary;
        session.addListener(refreshSummary);
        refreshSummary.run();
        return result;
    }

    void updateModel(final ReviewViewModel value) {
        model = Objects.requireNonNull(value, "value");
        selectedGuide.setText(value.selectedAtlasRegion()
                .map(region -> "Selected guide: " + region.displayName())
                .orElse("Select one atlas guide above to copy it, or draw a new polygon yourself."));
        convertGuide.setEnabled(value.selectedAtlasRegion().isPresent()
                && value.selectedAtlasContour().isPresent());
        refreshQuickRegionButtons();
        refreshSuggestedRoiName();
        refreshReviewStatus();
        canvas.setManualRoiState(session.snapshot(), mapping);
        refreshSimpleRegionControls();
    }

    void setActive(final boolean value) {
        active = value;
        canvas.setManualRoiEditingEnabled(value);
        canvas.setManualRoiVisible(true);
        if (value && trimPreview == null) {
            final ManualRoiTrimWorkspaceSnapshot workspace =
                    canvas.manualRoiTrimWorkspace();
            if (workspace.mode() != ManualRoiTrimMode.NONE) {
                recomputeTrimPreview(workspace);
            }
        }
        refreshTrimControls();
        refreshSimpleRegionControls();
        if (value) {
            canvas.requestFocusInWindow();
        }
    }

    private JPanel buildSimpleRegionControls() {
        final JPanel panel = new JPanel();
        panel.setName("simpleManualRegionControls");
        panel.setBorder(BorderFactory.createTitledBorder(
                "Place and refine atlas regions"));
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        simpleRegionSummary.setName("simpleRegionAvailability");
        panel.add(simpleRegionSummary);

        final JPanel actions = new JPanel(new java.awt.GridLayout(1, 2, 4, 0));
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);

        simpleRoiList.setName("simpleManualRoiList");
        simpleRoiList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        simpleRoiList.setVisibleRowCount(4);
        simpleRoiList.setCellRenderer(new RoiRenderer());
        simpleRoiList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !updating
                    && simpleRoiList.getSelectedValue() != null) {
                selectingSimpleList = true;
                try {
                    final ReviewerRoi selected = simpleRoiList
                            .getSelectedValue();
                    if (!session.snapshot().activeRoiId().equals(
                            Optional.of(selected.id()))) {
                        session.select(selected.id());
                    }
                } finally {
                    selectingSimpleList = false;
                }
            }
            if (!event.getValueIsAdjusting() && !updating) {
                refreshSimpleRegionControls();
            }
        });
        final JScrollPane roiScroll = new JScrollPane(simpleRoiList);
        roiScroll.setName("simpleManualRoiListScroll");
        roiScroll.setPreferredSize(new Dimension(230, 90));
        roiScroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        simplePlaceRegion.setName("simplePlaceAtlasRegion");
        simplePlaceRegion.setToolTipText(
                "Copy the selected verified atlas region into the image as an editable source-coordinate ROI");
        simplePlaceRegion.addActionListener(event -> placeSelectedAtlasRegion());
        actions.add(simplePlaceRegion);
        simpleExport.setName("simpleManualRoiExport");
        simpleExport.setToolTipText(
                "Choose channels, pinned Z/T and an output folder for the selected ROIs");
        simpleExport.addActionListener(event -> exportSelected(panel));
        actions.add(simpleExport);
        panel.add(actions);
        panel.add(roiScroll);

        final JLabel moveHint = new JLabel(
                "Select an ROI; drag to move, or rotate and resize below.");
        panel.add(moveHint);

        final JPanel geometry = new JPanel(new java.awt.GridLayout(2, 2, 4, 4));
        geometry.setAlignmentX(Component.LEFT_ALIGNMENT);
        simpleRotateCounterClockwise.setName("simpleRotateCounterClockwise");
        simpleRotateClockwise.setName("simpleRotateClockwise");
        simpleShrink.setName("simpleShrink");
        simpleEnlarge.setName("simpleEnlarge");
        simpleRotateCounterClockwise.setToolTipText(
                "Rotate the selected ROI around its own bounds centre as one undoable edit");
        simpleRotateClockwise.setToolTipText(
                "Rotate the selected ROI around its own bounds centre as one undoable edit");
        simpleShrink.setToolTipText(
                "Uniformly resize the selected ROI around its own bounds centre as one undoable edit");
        simpleEnlarge.setToolTipText(
                "Uniformly resize the selected ROI around its own bounds centre as one undoable edit");
        simpleRotateCounterClockwise.addActionListener(event ->
                transformSelectedRegion(Math.toRadians(-5.0), 1.0));
        simpleRotateClockwise.addActionListener(event ->
                transformSelectedRegion(Math.toRadians(5.0), 1.0));
        simpleShrink.addActionListener(event ->
                transformSelectedRegion(0.0, 0.9));
        simpleEnlarge.addActionListener(event ->
                transformSelectedRegion(0.0, 1.1));
        geometry.add(simpleRotateCounterClockwise);
        geometry.add(simpleRotateClockwise);
        geometry.add(simpleShrink);
        geometry.add(simpleEnlarge);
        panel.add(geometry);

        simpleUndo.setName("simpleRoiUndo");
        simpleRedo.setName("simpleRoiRedo");
        simpleUndo.addActionListener(event -> session.undo());
        simpleRedo.addActionListener(event -> session.redo());
        final JPanel history = new JPanel(new FlowLayout(
                FlowLayout.LEADING, 4, 2));
        history.add(simpleUndo);
        history.add(simpleRedo);
        history.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(history);

        final JPanel maskOptions = new JPanel(new FlowLayout(
                FlowLayout.LEADING, 4, 2));
        simplePreviewMask.setName("simplePreviewManualMask");
        simplePreviewMask.addActionListener(event -> {
            if (updating) return;
            preview.setSelected(simplePreviewMask.isSelected());
            canvas.setManualRoiPreviewVisible(simplePreviewMask.isSelected());
        });
        simpleSelectedForExport.setName("simpleSelectedRoiExportToggle");
        simpleSelectedForExport.addActionListener(event -> {
            if (updating) return;
            activeRoi().ifPresent(roi -> session.setSelectedForExport(
                    roi.id(), simpleSelectedForExport.isSelected()));
        });
        simpleIncludeUnion.setName("simpleCombinedMaskToggle");
        simpleIncludeUnion.addActionListener(event -> {
            if (!updating) includeUnion.setSelected(
                    simpleIncludeUnion.isSelected());
        });
        maskOptions.add(simplePreviewMask);
        maskOptions.add(simpleSelectedForExport);
        maskOptions.add(simpleIncludeUnion);
        maskOptions.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(maskOptions);

        simpleExportHelp.setName("simpleManualRoiExportHelp");
        simpleExportHelp.setRows(3);
        panel.add(simpleExportHelp);
        simpleStatus.setName("simpleManualRoiStatus");
        simpleStatus.setRows(2);
        panel.add(simpleStatus);
        refreshSimpleRegionControls();
        return panel;
    }

    private void refreshSimpleRegionControls() {
        if (simpleControls == null) return;
        final ReviewerRoiSession.Snapshot snapshot = session.snapshot();
        final ReviewerRoi activeRoi = snapshot.activeRoi().orElse(null);
        final boolean controlsReady = active && !displayGeometryBlocked
                && !exportRunning;
        final boolean regionReady = model != null
                && !model.atlasPlaneLoading()
                && model.atlasPlane().isPresent()
                && model.selectedAtlasRegion().isPresent()
                && model.selectedAtlasContour().filter(
                        SelectedAtlasContour::isPresent).isPresent();
        simpleRegionSummary.setText(regionReady
                ? "Ready to place the selected region."
                : model != null && model.atlasPlaneLoading()
                        ? "Loading the selected atlas plane…"
                        : "Select a verified atlas region present on this plane.");
        simplePlaceRegion.setEnabled(controlsReady && regionReady);
        simpleRoiList.setEnabled(controlsReady && !snapshot.rois().isEmpty());
        final boolean canTransform = controlsReady && activeRoi != null
                && activeRoi.finished() && activeRoi.visible();
        simpleRotateCounterClockwise.setEnabled(canTransform);
        simpleRotateClockwise.setEnabled(canTransform);
        simpleShrink.setEnabled(canTransform);
        simpleEnlarge.setEnabled(canTransform);
        simplePreviewMask.setSelected(preview.isSelected());
        simplePreviewMask.setEnabled(controlsReady && activeRoi != null
                && activeRoi.finished());
        simpleSelectedForExport.setSelected(activeRoi != null
                && activeRoi.selectedForExport());
        simpleSelectedForExport.setEnabled(controlsReady
                && activeRoi != null && activeRoi.finished());
        simpleIncludeUnion.setSelected(includeUnion.isSelected());
        simpleIncludeUnion.setEnabled(controlsReady
                && snapshot.exportableRois().size() > 1);
        simpleExport.setEnabled(controlsReady && exportReady());
        simpleUndo.setEnabled(controlsReady && session.canUndo());
        simpleRedo.setEnabled(controlsReady && session.canRedo());
        if (exportRunning) {
            simpleStatus.setText("Export in progress. Editing is paused until it finishes.");
        } else if (displayGeometryBlocked) {
            simpleStatus.setText("The display plane is changing. Controls will return when it is ready.");
        } else if (!active) {
            simpleStatus.setText("Open the manual region step to edit these outlines.");
        }

        final boolean wasUpdating = updating;
        updating = true;
        try {
            final Optional<String> selectedId = simpleRoiList
                    .getSelectedValue() == null ? Optional.empty()
                            : Optional.of(simpleRoiList.getSelectedValue().id());
            simpleRoiModel.clear();
            snapshot.rois().forEach(simpleRoiModel::addElement);
            final Optional<String> activeId = snapshot.activeRoiId();
            final Optional<String> preferred = activeId.isPresent()
                    ? activeId : selectedId;
            preferred.ifPresent(id -> {
                for (int index = 0; index < simpleRoiModel.size(); index++) {
                    if (simpleRoiModel.get(index).id().equals(id)) {
                        simpleRoiList.setSelectedIndex(index);
                        return;
                    }
                }
                simpleRoiList.clearSelection();
            });
            if (preferred.isEmpty()) simpleRoiList.clearSelection();
        } finally {
            updating = wasUpdating;
        }
    }

    private void placeSelectedAtlasRegion() {
        if (!active || displayGeometryBlocked || exportRunning) {
            simpleStatus.setText("Wait until the image display is ready before placing a region.");
            return;
        }
        final ReviewViewModel current = model;
        if (current == null || current.atlasPlaneLoading()
                || current.atlasPlane().isEmpty()
                || current.selectedAtlasRegion().isEmpty()
                || current.selectedAtlasContour().filter(
                        SelectedAtlasContour::isPresent).isEmpty()) {
            simpleStatus.setText("Select an atlas region that is present on this plane first.");
            refreshSimpleRegionControls();
            return;
        }
        try {
            final SelectedAtlasRegion region = current
                    .selectedAtlasRegion().orElseThrow();
            final ReviewerRoiSide side = Objects.requireNonNull(
                    defaultSide.get(), "defaultSide");
            final var plane = current.atlasPlane().orElseThrow();
            final List<List<Point2D>> atlasLoops = selectedRegionLoops(
                    plane.annotationId(), plane.width(), plane.height(),
                    region::contains, side);
            if (atlasLoops.isEmpty()) {
                throw new IllegalArgumentException(
                        "No outline exists on the chosen "
                                + side.displayName()
                                + " side. Try the other side or choose another region.");
            }
            final List<List<Point2D>> sourceLoops = atlasLoops.stream()
                    .map(loop -> loop.stream()
                            .map(current.reviewState()::mapAtlasToPreview)
                            .map(mapping::previewToSource)
                            .toList()).toList();
            final List<List<Point2D>> placedLoops = fitLoopsToSource(
                    sourceLoops, mapping.sourceWidth(), mapping.sourceHeight());
            final ReviewerRoiGuideLink guide = new ReviewerRoiGuideLink(
                    region.rootRegionId(), region.acronym(), region.name(),
                    true, current.reviewState().basis().atlas()
                            .identitySha256(), current.coronalLevel(),
                    current.reviewState().contentRevision());
            session.createFromGuideEvenOdd(
                    nameForNewRoi(region.acronym(), side), side, guide,
                    placedLoops);
            simpleStatus.setText("Placed " + region.acronym()
                    + ". Drag its outline on the image to line it up with tissue.");
            canvas.setManualRoiState(session.snapshot(), mapping);
            canvas.requestFocusInWindow();
        } catch (final IllegalArgumentException | IllegalStateException error) {
            simpleStatus.setText("Region not placed: " + error.getMessage());
        }
    }

    private void transformSelectedRegion(
            final double rotationRadians,
            final double scale) {
        if (!active || displayGeometryBlocked || exportRunning) {
            simpleStatus.setText("Wait until the image display is ready before editing the ROI.");
            return;
        }
        final ReviewerRoi roi = session.snapshot().activeRoi().orElse(null);
        if (roi == null || !roi.finished() || !roi.visible()) {
            simpleStatus.setText("Select a visible, finished ROI first.");
            return;
        }
        try {
            session.transformUniform(roi.id(), rotationRadians, scale);
            simpleStatus.setText("Updated " + roi.name()
                    + ". One ROI Undo restores the previous shape.");
            canvas.requestFocusInWindow();
        } catch (final IllegalArgumentException | IllegalStateException error) {
            simpleStatus.setText("ROI not changed: " + error.getMessage());
        }
    }

    void discardTransientDrawing() {
        session.cancelDraft();
        canvas.setManualRoiCaptureMode(false);
    }

    ManualRoiTrimWorkspaceSnapshot captureTrimWorkspace() {
        return canvas.manualRoiTrimWorkspace();
    }

    void restoreTrimWorkspace(
            final ManualRoiTrimWorkspaceSnapshot workspace) {
        final ManualRoiTrimWorkspaceSnapshot saved = Objects.requireNonNull(
                workspace, "workspace");
        canvas.manualRoiTrimWorkspace(saved);
        trimPreview = null;
        canvas.setManualRoiTrimPreview(null);
        recomputeTrimPreview(saved);
        refreshTrimControls();
    }

    void exportSelected(final Component owner) {
        if (displayGeometryBlocked || exportRunning) return;
        if (exportService.isEmpty()) {
            showError(owner, "Export unavailable",
                    "This test panel was opened without the original-source export service.");
            return;
        }
        final var snapshot = session.snapshot();
        if (snapshot.exportableRois().isEmpty()) {
            showError(owner, "Nothing selected",
                    "Finish and select at least one named ROI first.");
            return;
        }
        final JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Choose folder for exact manual ROI export");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showSaveDialog(owner) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        final Path folder = chooser.getSelectedFile().toPath();
        final var service = exportService.orElseThrow();
        final var currentSelection = imageScopeController == null
                ? org.atlasalign.application.export.ExportSelection.allChannels(service.verifiedSource().metadata(),
                        service.registrationInput().slice(), service.registrationInput().frame())
                : imageScopeController.exportSelection();
        final boolean explicitSelection = imageScopeController == null
                || imageScopeController.exportSelectionWasExplicitlySet();
        final var initialSelection = defaultsPreferences.load()
                .selectionForNewReview(service.verifiedSource().metadata(),
                        currentSelection, explicitSelection);
        final ExportSelectionPanel scope = new ExportSelectionPanel(service.verifiedSource().metadata(), initialSelection);
        final JPanel confirmation = new JPanel(new BorderLayout(0, 8));
        confirmation.add(new JLabel("<html>ROIs: " + snapshot.exportableRois().stream()
                .map(ReviewerRoi::name).map(ManualRoiEditorPanel::escapeHtml)
                .collect(java.util.stream.Collectors.joining(", "))
                + "<br>Folder: " + escapeHtml(folder.toString())
                + "<br>Zero-filled masked images still require the mask for quantitative measurements.</html>"), BorderLayout.NORTH);
        confirmation.add(scope, BorderLayout.CENTER);
        final boolean confirmed = imageScopeController == null ? JOptionPane.showConfirmDialog(owner, confirmation, "Review export selection",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION
                : ExportPreviewDialog.confirm(owner, confirmation, () -> ExportPreviewDialog.manual(imageScopeController.registrationPreview(),
                        service.registrationInput(), service.verifiedSource().metadata(), snapshot.exportableRois()));
        if (!confirmed || !exportReady()) return;
        final org.atlasalign.application.export.ExportSelection selection;
        try {
            selection = scope.selection();
            if (imageScopeController != null) imageScopeController.setExportSelection(selection);
        } catch (IllegalArgumentException invalid) {
            showError(owner, "Select channels", invalid.getMessage());
            return;
        }
        startExport(owner, folder, snapshot, selection);
    }

    /** Starts a prepared export, rechecking display and running state after the modal selection step. */
    void startExport(final Component owner, final Path folder,
            final ReviewerRoiSession.Snapshot snapshot,
            final org.atlasalign.application.export.ExportSelection selection) {
        if (closed || !exportReady() || snapshot.exportableRois().isEmpty()
                || !snapshot.sectionId().equals(session.snapshot().sectionId())) return;
        final boolean union = includeUnion.isSelected();
        final var exportContext = imageScopeController == null ? null
                : imageScopeController.captureExportContext(snapshot, union, selection);
        final String sectionId = snapshot.sectionId();
        final long generation = ++exportGeneration;
        final ExportCancellationToken cancellation =
                new ExportCancellationToken();
        exportCancellation = cancellation;
        setExportRunning(true);
        status.setText("Exporting untouched source pixels…");
        final SwingWorker<ManualRoiExportService.Result, String> worker =
                new SwingWorker<>() {
            @Override
            protected ManualRoiExportService.Result doInBackground() {
                return exportService.orElseThrow().export(folder, sourceName,
                        sectionId, snapshot.exportableRois(), union, selection,
                        cancellation,
                        (message, fraction) -> publish(message + " ("
                                + Math.round(fraction * 100) + "%)"));
            }

            @Override
            protected void process(final List<String> chunks) {
                if (!isCurrentExport(generation, sectionId, this)) return;
                status.setText(cancellation.isCancellationRequested()
                        ? "Cancelling export before publication…"
                        : chunks.get(chunks.size() - 1));
                updateCancelExportButton();
            }

            @Override
            protected void done() {
                ManualRoiExportService.Result result = null;
                Throwable failure = null;
                try {
                    result = get();
                } catch (final InterruptedException error) {
                    Thread.currentThread().interrupt();
                    failure = error;
                } catch (final java.util.concurrent.ExecutionException error) {
                    failure = error.getCause() == null ? error : error.getCause();
                }
                if (result != null && imageScopeController != null) {
                    try {
                        imageScopeController.recordCompletedExport(
                                result.publishedDirectory(), exportContext);
                    } catch (final RuntimeException ignored) {
                        // The output was already atomically published.
                    }
                }
                final boolean current = isCurrentExport(
                        generation, sectionId, this);
                if (exportWorker == this) {
                    exportWorker = null;
                    exportCancellation = null;
                }
                if (!current) {
                    exportRunning = false;
                    return;
                }
                setExportRunning(false);
                if (result != null) {
                    status.setText("Exported "
                            + snapshot.exportableRois().size()
                            + " ROI(s) to " + result.publishedDirectory());
                    if (!java.awt.GraphicsEnvironment.isHeadless()) JOptionPane.showMessageDialog(owner,
                            "Exact manual ROI export complete:\n"
                            + result.publishedDirectory(),
                            "AtlasAlign export complete",
                            JOptionPane.INFORMATION_MESSAGE);
                } else if (failure instanceof ExportCancelledException) {
                    status.setText("Export cancelled before publication; no output folder was published.");
                } else {
                    status.setText("Export failed — source and ROI draft unchanged");
                    if (!java.awt.GraphicsEnvironment.isHeadless()) showError(owner, "Manual ROI export failed",
                            rootMessage(failure == null
                                    ? new IllegalStateException("Export did not return a result")
                                    : failure));
                }
            }
        };
        exportWorker = worker;
        cancelExportButton.setVisible(true);
        updateCancelExportButton();
        worker.execute();
    }

    private void setExportRunning(final boolean running) {
        final boolean previous = exportRunning;
        exportRunning = running;
        refreshExportReadiness();
        firePropertyChange("exportRunning", previous, running);
    }

    private boolean isCurrentExport(final long generation,
            final String sectionId,
            final SwingWorker<ManualRoiExportService.Result, String> worker) {
        return !closed && exportGeneration == generation
                && exportWorker == worker
                && sectionId.equals(session.snapshot().sectionId());
    }

    private void requestExportCancellation() {
        final ExportCancellationToken cancellation = exportCancellation;
        if (cancellation != null && cancellation.isCancellationRequested()) {
            status.setText("Cancelling export before publication…");
        } else if (cancellation != null && cancellation.requestCancellation()) {
            status.setText("Cancelling export before publication…");
        } else {
            status.setText("Export is publishing; cancellation is no longer available.");
        }
        updateCancelExportButton();
    }

    private void updateCancelExportButton() {
        final ExportCancellationToken cancellation = exportCancellation;
        final boolean visible = exportRunning && !closed;
        cancelExportButton.setVisible(visible);
        cancelExportButton.setEnabled(visible && cancellation != null
                && cancellation.canRequestCancellation());
        cancelExportButton.setText(!visible ? "Cancel export"
                : cancellation != null && cancellation.isCancellationRequested()
                        ? "Cancelling…"
                        : cancellation != null && !cancellation.canRequestCancellation()
                                ? "Finishing export…" : "Cancel export");
    }

    private static String escapeHtml(final String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void buildUi() {
        final JPanel content = verticalPanel();
        content.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        selectionControls.setName("manualRoiFixedSelectionControls");
        selectionControls.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        selectionContext.setName("manualRoiSelectionContext");
        selectionContext.setRows(2);
        final JPanel fixedHeader = new JPanel(new BorderLayout(4, 0));
        fixedHeader.add(selectionContext, BorderLayout.CENTER);
        cancelExportButton.setName("manualRoiCancelExport");
        cancelExportButton.setVisible(false);
        cancelExportButton.addActionListener(event -> requestExportCancellation());
        fixedHeader.add(cancelExportButton, BorderLayout.EAST);
        selectionControls.add(fixedHeader, BorderLayout.NORTH);
        final JTextArea intro = text(
                "Create an ROI from the guide, then drag its cyan points to fit the tissue.");
        intro.setRows(2);
        intro.setName("manualRoiIntro");
        intro.setFont(intro.getFont().deriveFont(Font.BOLD));
        content.add(intro);

        selectedGuide.setRows(2);
        selectedGuide.setName("manualRoiSelectedGuideStatus");
        guideVertices.setSelectedIndex(0);
        guideVertices.setName("manualRoiGuideVertices");
        convertGuide.setName("manualRoiConvertGuide");
        convertGuide.setEnabled(false);
        convertGuide.setToolTipText(
                "Copy the selected atlas contour once as freely editable source-coordinate polygon vertices");
        convertGuide.addActionListener(event -> convertGuide());
        final JPanel guideRow = new JPanel(new BorderLayout(4, 0));
        guideRow.add(new JLabel("Initial editing detail"), BorderLayout.WEST);
        guideRow.add(guideVertices, BorderLayout.CENTER);
        final JTextArea guideExplanation = text(
                "Auto chooses a manageable number of editable points.");
        guideExplanation.setRows(2);
        content.add(section("Start from atlas guide",
                guideRow, convertGuide, guideExplanation));

        quickRegionButtons.setName("manualRoiQuickRegions");
        useDefaults.setName("manualRoiUseAsDefaults");
        resetDefaults.setName("manualRoiResetDefaults");
        useDefaults.setToolTipText(
                "Remember verified atlas regions linked to your ROIs, selected channels, automatic names and combined-mask choice for new reviews.");
        resetDefaults.setToolTipText(
                "Clear saved review defaults. Current ROIs and selections are left as they are.");
        final JTextArea quickRegionHelp = text(
                "Choose a verified Allen region directly. Saved region defaults appear here without another search; Use these as defaults remembers regions linked to your ROIs.");
        quickRegionHelp.setRows(2);
        content.add(section("Quick atlas regions", quickRegionButtons,
                quickRegionHelp, useDefaults, resetDefaults));
        useDefaults.addActionListener(event -> saveRoiEditorDefaults());
        resetDefaults.addActionListener(event -> resetRoiEditorDefaults());

        automaticRoiNames.setName("manualRoiAutomaticNames");
        suggestedRoiName.setName("manualRoiSuggestedName");
        automaticRoiNames.setToolTipText(
                "Use the section, registration channel, selected atlas region, and side for newly created ROIs. Existing names stay unchanged.");
        automaticRoiNames.addActionListener(event ->
                refreshSuggestedRoiName());
        final JTextArea namingHelp = text(
                "Automatic names apply only to new ROIs. Turn this off to use the name field for a custom name; existing and renamed ROIs keep their names.");
        namingHelp.setRows(2);
        content.add(section("Automatic ROI name", automaticRoiNames,
                suggestedRoiName, namingHelp));


        final JButton polygon = new JButton("Draw polygon");
        final JButton freehand = new JButton("Draw freehand");
        polygon.setName("manualRoiNewPolygon");
        freehand.setName("manualRoiNewFreehand");
        polygon.setToolTipText(
                "Click around the tissue to draw a new polygon export mask");
        freehand.setToolTipText(
                "Drag one continuous outline to draw a new export mask");
        polygon.addActionListener(event -> startNew(false));
        freehand.addActionListener(event -> startNew(true));

        final JButton addPiece = new JButton("Add separate piece");
        final JButton addHole = new JButton("Exclude area inside ROI");
        addPiece.setName("manualRoiAddPiece");
        addHole.setName("manualRoiAddHole");
        addPiece.setToolTipText(
                "Add another disconnected polygon to the selected named ROI");
        addHole.setToolTipText(
                "Draw around an area to leave out of the ROI, such as a tear or empty space. Source pixels are unchanged.");
        addPiece.addActionListener(event -> addPart(RoiPartOperation.ADD));
        addHole.addActionListener(event -> addPart(
                RoiPartOperation.SUBTRACT));
        finish.addActionListener(event -> runEdit("Polygon not finished",
                session::finishActivePart));
        finish.setName("manualRoiFinish");
        cancel.setName("manualRoiCancelUnfinished");
        cancel.addActionListener(event -> {
            session.cancelDraft();
            status.setText("Unfinished polygon discarded; finished ROIs retained");
        });
        final JPanel drawingTools = section("Draw or adjust pieces",
                polygon,
                freehand,
                addPiece,
                addHole,
                finish,
                cancel,
                text("Exclude area leaves a hole in the exported ROI, for example around a tear. It does not erase image pixels."));
        drawingTools.setVisible(true);
        final javax.swing.JToggleButton moreDrawing = new javax.swing.JToggleButton("Drawing tools", true);
        moreDrawing.setName("manualRoiMoreDrawing");
        moreDrawing.addActionListener(event -> {
            drawingTools.setVisible(moreDrawing.isSelected());
            revalidate();
        });
        content.add(moreDrawing);
        drawingTools.add(selectedGuide);
        content.add(drawingTools);

        roiList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        roiList.setName("manualRoiList");
        roiList.setVisibleRowCount(3);
        roiList.setCellRenderer(new RoiRenderer());
        roiList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !updating
                    && roiList.getSelectedValue() != null) {
                selectingList = true;
                try { session.select(roiList.getSelectedValue().id()); }
                finally { selectingList = false; }
            }
            if (!event.getValueIsAdjusting() && !updating) {
                refreshSelectionControls();
            }
        });
        final JScrollPane listScroll = new JScrollPane(roiList);
        listScroll.setName("manualRoiListScroll");
        listScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        listScroll.setPreferredSize(new Dimension(280, 66));
        listScroll.setMinimumSize(new Dimension(1, 48));
        roiList.setToolTipText("Shift-click or Command-click to select multiple ROIs for deletion");
        selectionControls.add(listScroll, BorderLayout.CENTER);
        roiReviewStatus.setName("manualRoiReviewStatus");
        roiReviewStatus.setRows(3);
        content.add(roiReviewStatus);

        selectedVertices.setSelectedIndex(0);
        selectedVertices.setName("manualRoiSelectedVertexCount");
        selectedVertices.addActionListener(event -> {
            if (!updating) {
                refreshPointControls();
            }
        });
        selectedVertexCount.setName("manualRoiVertexCountSummary");
        applyVertexCount.setName("manualRoiApplyVertexCount");
        applyVertexCount.setToolTipText(
                "Reduce the selected finished ROI as one undoable ROI edit");
        applyVertexCount.addActionListener(event -> applySelectedPointCount());
        final JPanel selectedPointRow = new JPanel(new BorderLayout(4, 0));
        selectedPointRow.add(selectedVertices, BorderLayout.CENTER);
        selectedPointRow.add(applyVertexCount, BorderLayout.EAST);
        final JTextArea pointHelp = text(
                "Simplify reduces existing vertices. Shift-click edge: add. Right-click point: remove.");
        pointHelp.setRows(2);
        content.add(section("Selected ROI points",
                selectedVertexCount, selectedPointRow, pointHelp));

        trimToolGroup.add(removePiecesTool);
        trimToolGroup.add(cutAreaTool);
        removePiecesTool.setName("manualRoiTrimRemovePieces");
        cutAreaTool.setName("manualRoiTrimCutArea");
        cutShape.setName("manualRoiTrimCutShape");
        previewSelectedPieces.setName("manualRoiTrimPreviewSelected");
        finishCutDraft.setName("manualRoiTrimFinishCut");
        applyTrim.setName("manualRoiTrimApply");
        cancelTrim.setName("manualRoiTrimCancel");
        trimHelp.setName("manualRoiTrimHelp");
        removePiecesTool.setToolTipText(
                "Remove a complete connected part of the final ROI, including parts made by overlaps and earlier cuts");
        cutAreaTool.setToolTipText(
                "Draw a rectangle, polygon, or freehand area to subtract from the active ROI");
        final JTextArea trimInstructions = text(
                "Click a finished ROI piece or rectangle-select its dots, then preview. "
                + "Cuts can cross an edge, leave holes, or split a piece. "
                + "Review the highlighted area before applying; ROI Undo restores one trim.");
        trimInstructions.setRows(3);
        final JPanel cutRow = new JPanel(new java.awt.GridLayout(0, 1, 4, 4));
        final JPanel cutSelector = new JPanel(new BorderLayout(4, 0));
        cutSelector.add(new JLabel("Cut shape"), BorderLayout.WEST);
        cutSelector.add(cutShape, BorderLayout.CENTER);
        cutRow.add(cutSelector);
        cutRow.add(finishCutDraft);
        final JPanel trimActions = new JPanel(new java.awt.GridLayout(0, 2, 4, 4));
        trimActions.add(previewSelectedPieces);
        trimActions.add(applyTrim);
        trimActions.add(cancelTrim);
        trimActions.add(trimHelp);
        content.add(section("Trim the active finished ROI",
                removePiecesTool, cutAreaTool, cutRow, trimActions,
                trimInstructions, WorkflowHelp.firstUseHint("trimming", "Preview the highlighted area, then Apply. Every trim can be undone with ROI Undo.")));
        removePiecesTool.addActionListener(event -> {
            if (!updating && removePiecesTool.isSelected()) {
                beginTrimMode(ManualRoiTrimMode.REMOVE_PIECES);
            }
        });
        cutAreaTool.addActionListener(event -> {
            if (!updating && cutAreaTool.isSelected()) {
                beginTrimMode(selectedCutMode());
            }
        });
        cutShape.addActionListener(event -> {
            if (!updating && cutAreaTool.isSelected()) {
                beginTrimMode(selectedCutMode());
            }
        });
        previewSelectedPieces.addActionListener(event ->
                previewSelectedPieces());
        finishCutDraft.addActionListener(event -> {
            if (!canvas.finishManualRoiTrimCutDraft()) {
                status.setText("Add at least three cut vertices first.");
            }
        });
        applyTrim.addActionListener(event -> applyTrimPreview());
        cancelTrim.addActionListener(event -> cancelTrimDraft());
        trimHelp.addActionListener(event ->
                WorkflowHelp.show(this, "trimming"));

        roiSide.addActionListener(event -> {
            if (!updating && activeRoi().isPresent()) {
                runEdit("ROI side not changed", () -> session.setSide(
                        activeRoi().orElseThrow().id(),
                        (ReviewerRoiSide) roiSide.getSelectedItem()));
            }
            if (!updating) {
                refreshSuggestedRoiName();
            }
        });
        visible.addActionListener(event -> {
            if (!updating && activeRoi().isPresent()) {
                session.setVisible(activeRoi().orElseThrow().id(),
                        visible.isSelected());
            }
        });
        selectedForExport.addActionListener(event -> {
            if (!updating && activeRoi().isPresent()) {
                session.setSelectedForExport(
                        activeRoi().orElseThrow().id(),
                        selectedForExport.isSelected());
            }
        });
        final JPanel selectedForm = verticalPanel();
        visible.setName("manualRoiVisible");
        visible.setToolTipText("Show or hide this ROI on the image. Include in export is a separate choice.");
        final JPanel visibilityRow = new JPanel(new java.awt.GridLayout(1, 2, 4, 0));
        visibilityRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        visibilityRow.add(visible);
        visibilityRow.add(selectedForExport);
        selectedForm.add(visibilityRow);

        rename.setName("manualRoiRename");
        duplicate.setName("manualRoiDuplicate");
        delete.setName("manualRoiDeleteSelected");
        delete.setToolTipText("Delete the selected ROI rows. ROI Undo restores the complete deletion.");
        rename.addActionListener(event -> activeRoi().ifPresent(roi ->
                runEdit("ROI not renamed", () -> session.rename(
                        roi.id(), roiName.getText()))));
        duplicate.addActionListener(event -> activeRoi().ifPresent(roi ->
                runEdit("ROI not duplicated", () ->
                        session.duplicate(roi.id()))));
        delete.addActionListener(event -> {
            final var ids = roiList.getSelectedValuesList().stream()
                    .map(ReviewerRoi::id).toList();
            runEdit("ROIs not deleted", () -> session.deleteAll(ids));
            status.setText("Deleted " + ids.size() + " ROI(s). ROI Undo restores them.");
        });
        final JPanel nameRow = new JPanel(new BorderLayout(4, 0));
        final JLabel nameLabel = new JLabel("Name");
        nameLabel.setLabelFor(roiName);
        roiName.setName("manualRoiName");
        roiSide.setName("manualRoiSide");
        nameRow.add(nameLabel, BorderLayout.WEST);
        nameRow.add(roiName, BorderLayout.CENTER);
        final JPanel sideRow = new JPanel(new BorderLayout(4, 0));
        final JLabel sideLabel = new JLabel("Side");
        sideLabel.setLabelFor(roiSide);
        sideRow.add(sideLabel, BorderLayout.WEST);
        sideRow.add(roiSide, BorderLayout.CENTER);
        nameRow.add(sideRow, BorderLayout.EAST);
        nameRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        selectedForm.add(nameRow, 0);
        final JPanel selectedActions = new JPanel(new java.awt.GridLayout(1, 3, 4, 0));
        selectedActions.setAlignmentX(Component.LEFT_ALIGNMENT);
        selectedActions.add(rename);
        selectedActions.add(duplicate);
        selectedActions.add(delete);
        selectedForm.add(selectedActions);
        importProgress.setStringPainted(true);
        importProgress.setName("manualRoiImportProgress");
        cancelImport.setName("manualRoiCancelImport");
        cancelImport.addActionListener(event -> cancelImport());
        importStatus.add(importProgress, BorderLayout.CENTER);
        importStatus.add(cancelImport, BorderLayout.EAST);
        importStatus.setAlignmentX(Component.LEFT_ALIGNMENT);
        importStatus.setVisible(false);
        selectedForm.add(importStatus);
        selectionControls.add(selectedForm, BorderLayout.SOUTH);

        undo.addActionListener(event -> session.undo());
        redo.addActionListener(event -> session.redo());
        undo.setName("manualRoiUndo");
        redo.setName("manualRoiRedo");
        final JPanel historyRow = row(undo, redo);
        historyRow.setVisible(false); // Contextual ROI Undo/Redo live in the fixed footer.
        content.add(historyRow);

        final JButton sendManager = new JButton("Send to ROI Manager");
        final JButton importManager = new JButton("Import Fiji ROI");
        sendManager.setName("manualRoiSendToManager");
        importManager.setName("manualRoiImportFromManager");
        sendManager.setToolTipText(
                "Send the selected outline to Fiji's ROI Manager");
        importManager.setToolTipText(
                "Copy the selected Fiji ROI Manager outline into this editor as a source-coordinate polygon");
        sendManager.addActionListener(event -> sendToRoiManager());
        importManager.addActionListener(event -> importFromRoiManager());
        drawingTools.add(sendManager);
        drawingTools.add(importManager);

        preview.addActionListener(event -> {
            canvas.setManualRoiPreviewVisible(preview.isSelected());
            status.setText(preview.isSelected()
                    ? "Preview: selected ROI bright; remaining tissue 20%"
                    : "Normal tissue display");
        });
        preview.setName("manualRoiPreview");
        content.add(preview);

        drawingTools.add(text("Hover near an outline to reveal its handles. "
                + "Drag a handle to move that point or an edge to move its two "
                + "endpoints. Drag inside a finished ROI to move it; "
                + "Option/Alt-drag also works near thin edges and handles. "
                + "Shift-click adds a vertex; right-click removes one."));
        export.addActionListener(event -> exportSelected(this));
        selectedForExport.setName("manualRoiIncludeInExport");
        includeUnion.setName("manualRoiIncludeUnion");
        includeUnion.addItemListener(event -> firePropertyChange(
                "exportOptions", null, includeUnion.isSelected()));
        export.setName("manualRoiExport");
        content.add(includeUnion);
        export.setVisible(false); // Export is the next workflow step.
        content.add(export);
        status.setRows(2);
        content.add(status);
        for (final Component child : content.getComponents()) {
            if (child instanceof JComponent component) component.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        add(selectionControls, BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
    }

    /** The workflow shell reparents this existing form outside its tools scroller. */
    JComponent fixedSelectionControls() {
        return selectionControls;
    }

    private void refreshSelectionControls() {
        final var roi = activeRoi();
        final int count = roiList.getSelectedIndices().length;
        final String context = roi.map(value -> "Editing: " + value.name()
                + "\n" + (count > 1
                        ? count + " ROIs selected · Fields edit only this ROI"
                        : "Your ROIs · Shift / ⌘ selects several"))
                .orElse("Your ROIs\nCreate an ROI from a guide, or draw one below.");
        selectionContext.setText(context);
        selectionContext.setToolTipText(context);
        delete.setText(count > 1 ? "Delete " + count + " ROIs" : "Delete ROI");
        delete.setEnabled(count > 0);
        rename.setEnabled(roi.isPresent());
        duplicate.setEnabled(roi.isPresent());
        roiName.setEnabled(roi.isPresent());
        roiSide.setEnabled(roi.isPresent());
        visible.setEnabled(roi.isPresent());
        selectedForExport.setEnabled(roi.isPresent());
    }

    private void wireCanvas() {
        canvas.setManualRoiState(session.snapshot(), mapping);
        canvas.setManualRoiListener(new ManualRoiCanvasLayer.Listener() {
            @Override
            public void select(final String roiId) {
                runEdit("ROI not selected", () -> session.select(roiId));
            }

            @Override
            public void addVertex(final Point2D sourcePoint) {
                runEdit("ROI vertex not added", () ->
                        session.addVertex(sourcePoint));
            }

            @Override
            public void addFreehandVertices(
                    final List<Point2D> sourcePoints) {
                runEdit("Freehand ROI not added", () ->
                        session.addVertices(sourcePoints));
            }

            @Override
            public void moveVertex(final String roiId, final String partId,
                    final String vertexId, final Point2D sourcePoint) {
                runEdit("ROI vertex not moved", () -> session.moveVertex(
                        roiId, partId, vertexId, sourcePoint));
            }

            @Override
            public void translateVertices(String roiId, java.util.Set<String> ids, double dx, double dy) {
                runEdit("ROI points not moved", () -> session.translateVertices(roiId, ids, dx, dy));
            }

            @Override
            public void insertAfter(final String roiId, final String partId,
                    final String vertexId, final Point2D sourcePoint) {
                runEdit("ROI vertex not inserted", () ->
                        session.insertAfter(roiId, partId, vertexId,
                                sourcePoint));
            }

            @Override
            public void deleteVertex(final String roiId, final String partId,
                    final String vertexId) {
                runEdit("ROI vertex not deleted", () ->
                        session.deleteVertex(roiId, partId, vertexId));
            }

            @Override
            public void translate(final String roiId, final double sourceDx,
                    final double sourceDy) {
                runEdit("ROI not moved", () -> session.translate(
                        roiId, sourceDx, sourceDy));
            }

            @Override
            public void previewRemoveAt(final Point2D sourcePoint) {
                previewTrim("ROI piece not selected", () ->
                        session.previewRemovePieceAt(sourcePoint));
            }

            @Override
            public void previewRemoveSelected(final Set<String> ids) {
                previewTrim("ROI pieces not selected", () ->
                        session.previewRemovePiecesAtVertices(ids));
            }

            @Override
            public void previewCut(final List<Point2D> sourceVertices) {
                previewTrim("ROI cut not previewed", () ->
                        session.previewCut(sourceVertices));
            }
        });
    }

    private void sessionChanged() {
        if (SwingUtilities.isEventDispatchThread()) {
            refresh();
        } else {
            SwingUtilities.invokeLater(this::refresh);
        }
    }

    private void refresh() {
        final var snapshot = session.snapshot();
        updating = true;
        try {
            final var selectedIds = roiList.getSelectedValuesList().stream()
                    .map(ReviewerRoi::id).toList();
            roiModel.clear();
            snapshot.rois().forEach(roiModel::addElement);
            snapshot.activeRoi().ifPresentOrElse(roi -> {
                if (selectingList || selectedIds.size() > 1 && selectedIds.contains(roi.id())) {
                    for (int i = 0; i < roiModel.size(); i++) {
                        if (selectedIds.contains(roiModel.get(i).id())) roiList.addSelectionInterval(i, i);
                    }
                } else {
                    roiList.setSelectedValue(roi, false);
                }
                setNameWithoutScrolling(roi.name());
                roiSide.setSelectedItem(roi.side());
                visible.setSelected(roi.visible());
                selectedForExport.setSelected(roi.selectedForExport());
            }, () -> roiList.clearSelection());
            finish.setEnabled(snapshot.activePart().isPresent());
            cancel.setEnabled(snapshot.activePart().isPresent());
            undo.setEnabled(session.canUndo());
            redo.setEnabled(session.canRedo());
            refreshExportReadiness();
        } finally {
            updating = false;
        }
        refreshPointControls();
        refreshSelectionControls();
        refreshReviewStatus();
        refreshSuggestedRoiName();
        canvas.setManualRoiState(snapshot, mapping);
        if (trimPreview != null
                && (trimPreview.baseRevision() != snapshot.revision()
                    || !snapshot.activeRoiId().equals(
                            Optional.of(trimPreview.roiId())))) {
            trimPreview = null;
            canvas.setManualRoiTrimPreview(null);
            status.setText("The ROI changed. The old trim preview was cleared; the cut draft is still available.");
        }
        canvas.setManualRoiVisible(true);
        canvas.repaint();
        refreshTrimControls();
    }

    private void setNameWithoutScrolling(final String name) {
        if (roiName.getText().equals(name)) return;
        final var caret = (javax.swing.text.DefaultCaret) roiName.getCaret();
        final int policy = caret.getUpdatePolicy();
        caret.setUpdatePolicy(javax.swing.text.DefaultCaret.NEVER_UPDATE);
        try { roiName.setText(name); }
        finally { caret.setUpdatePolicy(policy); }
    }

    private void refreshReviewStatus() {
        final var active = session.snapshot().activeRoi();
        roiReviewStatus.setText(active.map(roi ->
                (roi.finished() ? "Closed outline — check anatomy before export." : "Unfinished — finish the outline before export.")
                + (roi.guideLink().filter(guide -> model != null
                    && (guide.coronalLevel() != model.coronalLevel()
                    || guide.alignmentRevision() != model.reviewState().contentRevision()
                    || !guide.atlasIdentityHash().equals(model.reviewState()
                            .basis().atlas().identitySha256()))).isPresent()
                    ? " Guide changed; your ROI stayed fixed." : ""))
                .orElse("Select an ROI to edit. Shift / ⌘-click to select several."));
        roiReviewStatus.setToolTipText(active.map(roi -> reviewStatus(roi, model)).orElse(""));
    }

    private void beginTrimMode(final ManualRoiTrimMode mode) {
        if (!active) {
            return;
        }
        trimPreview = null;
        canvas.setManualRoiTrimPreview(null);
        canvas.setManualRoiTrimMode(mode);
        final ReviewerRoi roi = activeRoi().orElse(null);
        status.setText(roi == null || !roi.finished() || !roi.visible()
                ? "Select a visible, finished ROI before trimming it."
                : mode == ManualRoiTrimMode.REMOVE_PIECES
                    ? "Click inside a connected piece, or rectangle-select its dots and choose Preview selected dots."
                    : switch (mode) {
                        case CUT_RECTANGLE -> "Drag a rectangle across the area to remove.";
                        case CUT_POLYGON -> "Click polygon vertices, then choose Preview cut area.";
                        case CUT_FREEHAND -> "Drag one continuous cut boundary.";
                        default -> "Choose a trim tool.";
                    });
        refreshTrimControls();
    }

    private ManualRoiTrimMode selectedCutMode() {
        final CutShapeChoice choice = (CutShapeChoice)
                cutShape.getSelectedItem();
        return choice == null ? ManualRoiTrimMode.CUT_RECTANGLE
                : choice.mode;
    }

    private void previewSelectedPieces() {
        if (!active) {
            return;
        }
        final Set<String> selected = canvas.selectedDotIds();
        if (selected.isEmpty()) {
            status.setText("Select one or more dots with the rectangle selection tool first.");
            return;
        }
        previewTrim("ROI pieces not selected", () ->
                session.previewRemovePiecesAtVertices(selected));
    }

    private void previewTrim(final String errorTitle,
            final Supplier<ReviewerRoiSession.TrimPreview> operation) {
        if (!active) {
            return;
        }
        try {
            trimPreview = operation.get();
            canvas.setManualRoiTrimPreview(trimPreview);
            switch (trimPreview.status()) {
                case READY -> status.setText(
                        "Preview shown in red. Apply trim to make one ROI edit, or cancel to keep the current outline.");
                case NO_CHANGE -> status.setText(
                        "No ROI area would be removed. The outline is unchanged.");
                case WOULD_EMPTY_ROI -> status.setText(
                        "This would erase the whole ROI. The outline is unchanged; use Delete selected if you want to remove the ROI.");
            }
            refreshTrimControls();
            canvas.repaint();
        } catch (final RuntimeException error) {
            trimPreview = null;
            canvas.setManualRoiTrimPreview(null);
            refreshTrimControls();
            showError(this, errorTitle, rootMessage(error));
        }
    }

    private void applyTrimPreview() {
        if (!active || trimPreview == null) {
            return;
        }
        final ReviewerRoiSession.TrimPreview confirmed = trimPreview;
        try {
            session.applyTrim(confirmed);
            cancelTrimDraft();
            status.setText("Trim applied as one ROI edit. ROI Undo restores the exact previous outline.");
        } catch (final RuntimeException error) {
            if (trimPreview != null && (trimPreview.baseRevision()
                    != session.snapshot().revision()
                    || !session.snapshot().activeRoiId().equals(
                            Optional.of(trimPreview.roiId())))) {
                trimPreview = null;
                canvas.setManualRoiTrimPreview(null);
            }
            refreshTrimControls();
            showError(this, "ROI trim not applied", rootMessage(error));
        }
    }

    private void cancelTrimDraft() {
        if (!active) {
            return;
        }
        trimPreview = null;
        canvas.setManualRoiTrimMode(ManualRoiTrimMode.NONE);
        canvas.setManualRoiTrimPreview(null);
        trimToolGroup.clearSelection();
        status.setText("Trim canceled. The active ROI is unchanged.");
        refreshTrimControls();
        canvas.repaint();
    }

    private void recomputeTrimPreview(
            final ManualRoiTrimWorkspaceSnapshot saved) {
        if (saved.mode() == ManualRoiTrimMode.NONE) {
            trimToolGroup.clearSelection();
            return;
        }
        if (saved.mode() == ManualRoiTrimMode.REMOVE_PIECES) {
            removePiecesTool.setSelected(true);
        } else {
            cutAreaTool.setSelected(true);
            for (int index = 0; index < cutShape.getItemCount(); index++) {
                if (cutShape.getItemAt(index).mode == saved.mode()) {
                    cutShape.setSelectedIndex(index);
                    break;
                }
            }
        }
        final ReviewerRoi activeRoi = activeRoi().orElse(null);
        if (activeRoi == null || saved.targetRoiId().isEmpty()
                || !activeRoi.id().equals(saved.targetRoiId().orElseThrow())) {
            status.setText("Trim draft restored. Select its original ROI to preview it again.");
            return;
        }
        if (saved.mode() == ManualRoiTrimMode.REMOVE_PIECES) {
            if (saved.removeSeed().isPresent()) {
                previewTrim("Saved ROI trim not restored", () ->
                        session.previewRemovePieceAt(
                                saved.removeSeed().orElseThrow()));
            } else if (!saved.selectedVertexIds().isEmpty()) {
                previewTrim("Saved ROI trim not restored", () ->
                        session.previewRemovePiecesAtVertices(Set.copyOf(
                                saved.selectedVertexIds())));
            }
        } else if (saved.cutReady() && saved.cutVertices().size() >= 3) {
            previewTrim("Saved ROI cut not restored", () ->
                    session.previewCut(saved.cutVertices()));
        } else {
            status.setText("Trim draft restored. Finish or preview the cut area to review it.");
        }
    }

    private void refreshTrimControls() {
        final ReviewerRoi roi = activeRoi().orElse(null);
        final boolean canEdit = active && !displayGeometryBlocked
                && !exportRunning && roi != null && roi.finished()
                && roi.visible();
        final ManualRoiTrimWorkspaceSnapshot workspace =
                canvas.manualRoiTrimWorkspace();
        updating = true;
        try {
            if (workspace.mode() == ManualRoiTrimMode.NONE) {
                trimToolGroup.clearSelection();
            } else if (workspace.mode() == ManualRoiTrimMode.REMOVE_PIECES) {
                removePiecesTool.setSelected(true);
            } else {
                cutAreaTool.setSelected(true);
                for (int index = 0; index < cutShape.getItemCount(); index++) {
                    if (cutShape.getItemAt(index).mode == workspace.mode()) {
                        cutShape.setSelectedIndex(index);
                        break;
                    }
                }
            }
        } finally {
            updating = false;
        }
        removePiecesTool.setEnabled(canEdit);
        cutAreaTool.setEnabled(canEdit);
        cutShape.setEnabled(canEdit && cutAreaTool.isSelected());
        previewSelectedPieces.setEnabled(canEdit
                && workspace.mode() == ManualRoiTrimMode.REMOVE_PIECES
                && !canvas.selectedDotIds().isEmpty());
        finishCutDraft.setEnabled(canEdit
                && workspace.mode() == ManualRoiTrimMode.CUT_POLYGON
                && !workspace.cutReady()
                && workspace.cutVertices().size() >= 3);
        applyTrim.setEnabled(canEdit && trimPreview != null
                && trimPreview.status()
                        == ReviewerRoiSession.TrimStatus.READY
                && trimPreview.baseRevision() == session.snapshot().revision()
                && session.snapshot().activeRoiId().equals(
                        Optional.of(trimPreview.roiId())));
        cancelTrim.setEnabled(canEdit
                && workspace.mode() != ManualRoiTrimMode.NONE);
    }

    private void refreshPointControls() {
        final ReviewerRoi roi = session.snapshot().activeRoi().orElse(null);
        if (roi == null) {
            selectedVertexCount.setText("Select an ROI to edit its points");
            applyVertexCount.setEnabled(false);
            return;
        }
        final int current = ReviewerRoiVertexReducer.vertexCount(roi);
        selectedVertexCount.setText(current + " points · "
                + roi.parts().size() + " part" + (roi.parts().size() == 1 ? "" : "s"));
        final PointCountChoice choice = (PointCountChoice)
                selectedVertices.getSelectedItem();
        // Auto is calculated only after the explicit Apply click so routine
        // selection and drag refreshes never run dense contour analysis.
        final int target = choice.automatic()
                ? 3 * roi.parts().size() : choice.points();
        applyVertexCount.setEnabled(roi.finished()
                && target >= 3 * roi.parts().size()
                && target < current);
    }

    private void applySelectedPointCount() {
        final ReviewerRoi roi = activeRoi().orElse(null);
        if (roi == null) {
            return;
        }
        runEdit("ROI points not reduced", () -> {
            final PointCountChoice choice = (PointCountChoice)
                    selectedVertices.getSelectedItem();
            final int before = ReviewerRoiVertexReducer.vertexCount(roi);
            final int target = choice.resolve(roi,
                    mapping.sourceWidth(), mapping.sourceHeight());
            session.reduceVertices(roi.id(), target);
            final int after = ReviewerRoiVertexReducer.vertexCount(
                    session.snapshot().activeRoi().orElseThrow());
            status.setText(after < before
                    ? "Reduced '" + roi.name() + "' from " + before
                            + " to " + after
                            + " editable points. ROI Undo restores the exact prior polygon."
                    : "'" + roi.name() + "' already has " + before
                            + " points; add more only where needed with Shift-click.");
        });
    }

    static String reviewStatus(final ReviewerRoi roi, final ReviewViewModel model) {
        final String geometry = roi.finished() ? "Finished outline" : "Unfinished outline";
        final String exportState = roi.finished() && roi.selectedForExport()
                ? "Selected for exact polygon export" : "Not exportable or not selected";
        final String provenance = roi.guideLink().map(guide -> {
            final boolean changed = model != null
                    && (guide.coronalLevel() != model.coronalLevel()
                    || guide.alignmentRevision() != model.reviewState().contentRevision()
                    || !guide.atlasIdentityHash().equals(model.reviewState().basis()
                            .atlas().identitySha256()));
            return "Copied guide: " + guide.acronym() + " at AP index " + guide.coronalLevel()
                    + (changed ? ". Alignment changed since copy; polygon preserved."
                            : ". Independent source-coordinate polygon.");
        }).orElse("Drawn/imported polygon; no atlas guide link.");
        return roi.name() + " — " + geometry + ". " + exportState + ".\n"
                + "Anatomical review is not recorded automatically; check against tissue.\n"
                + provenance;
    }

    private void startNew(final boolean freehand) {
        runEdit("ROI not started", () -> {
            final ReviewerRoiSide side = defaultSide.get();
            final String region = model == null ? "ROI"
                    : model.selectedAtlasRegion()
                            .map(SelectedAtlasRegion::acronym)
                            .orElse("ROI");
            session.newPolygon(nameForNewRoi(region, side), side,
                    RoiPartOperation.ADD);
            canvas.setManualRoiCaptureMode(freehand);
            status.setText(freehand
                    ? "Drag one continuous freehand boundary, then Finish outline"
                    : "Click polygon vertices, then Finish outline");
            if (active) {
                canvas.requestFocusInWindow();
            }
        });
    }

    private void addPart(final RoiPartOperation operation) {
        runEdit("Polygon part not started", () -> {
            session.addPart(operation);
            canvas.setManualRoiCaptureMode(false);
            status.setText(operation == RoiPartOperation.ADD
                    ? "Draw another piece belonging to this named ROI"
                    : "Draw the hole to exclude from this named ROI");
        });
    }

    private void convertGuide() {
        if (model == null || model.selectedAtlasContour().isEmpty()
                || model.selectedAtlasRegion().isEmpty()) {
            showError(this, "Guide unavailable",
                    "Choose an anatomy guide that is present on this AP plane first.");
            return;
        }
        runEdit("Guide not converted", () -> {
            final SelectedAtlasContour contour = model
                    .selectedAtlasContour().orElseThrow();
            final SelectedAtlasRegion region = model
                    .selectedAtlasRegion().orElseThrow();
            final ReviewerRoiSide side = defaultSide.get();
            final List<List<Point2D>> atlasLoops = loopsForSide(
                    contour, side);
            if (atlasLoops.isEmpty()) {
                throw new IllegalArgumentException(
                        "The selected guide has no contour on the active side at this plane");
            }
            final List<List<Point2D>> sourceLoops = atlasLoops.stream()
                    .map(loop -> loop.stream()
                            .map(model.reviewState()::mapAtlasToPreview)
                            .map(mapping::previewToSource)
                            .map(this::clampSource)
                            .toList()).toList();
            final PointCountChoice choice = (PointCountChoice)
                    guideVertices.getSelectedItem();
            final int target = choice.resolve(sourceLoops,
                    mapping.sourceWidth(), mapping.sourceHeight());
            final List<List<Point2D>> sampled = resampleLoops(
                    sourceLoops, target);
            final int count = sampled.stream().mapToInt(List::size).sum();
            final ReviewerRoiGuideLink guide = new ReviewerRoiGuideLink(
                    region.rootRegionId(), region.acronym(), region.name(),
                    true, model.reviewState().basis().atlas()
                            .identitySha256(),
                    model.coronalLevel(),
                    model.reviewState().contentRevision());
            session.createFromGuide(nameForNewRoi(region.acronym(), side),
                    side, guide, sampled);
            status.setText("Created " + region.acronym() + " with " + count
                    + " points" + (choice.automatic() ? " (Auto)" : "")
                    + ". Drag cyan points to refine.");
        });
    }

    private String nameForNewRoi(
            final String regionAcronym,
            final ReviewerRoiSide side) {
        if (!automaticRoiNames.isSelected()) {
            return ManualRoiNaming.forNewRoi(false, roiName.getText(), "unused");
        }
        final String suggestion = ManualRoiNaming.suggestion(
                session.snapshot().sectionId(),
                imageScopeController == null ? 1
                        : imageScopeController.registrationInput().channel(),
                regionAcronym, side);
        final String unique = ManualRoiNaming.uniqueSuggestion(suggestion,
                session.snapshot().rois().stream()
                        .map(ReviewerRoi::name).toList());
        return ManualRoiNaming.forNewRoi(true, roiName.getText(), unique);
    }

    private void applyRememberedEditorDefaults() {
        if (!savedDefaults.saved()
                || imageScopeController.exportSelectionWasExplicitlySet()
                || !session.snapshot().rois().isEmpty()) {
            return;
        }
        automaticRoiNames.setSelected(savedDefaults.automaticRoiNames());
        includeUnion.setSelected(savedDefaults.combinedUnion());
    }

    private void saveRoiEditorDefaults() {
        if (imageScopeController == null || displayGeometryBlocked
                || exportRunning) {
            return;
        }
        try {
            final var metadata = imageScopeController.state().basis()
                    .sourceSnapshot().metadata();
            final List<String> guideRegions = session.snapshot().rois()
                    .stream().flatMap(roi -> roi.guideLink().stream())
                    .map(ReviewerRoiGuideLink::acronym).distinct().toList();
            final var selection = imageScopeController.exportSelection();
            defaultsPreferences.saveRoiEditorDefaults(metadata,
                    selection.channels(), guideRegions,
                    includeUnion.isSelected(),
                    automaticRoiNames.isSelected());
            savedDefaults = defaultsPreferences.load();
            refreshQuickRegionButtons();
            final String regionStatus = guideRegions.isEmpty()
                    ? savedDefaults.regionAcronyms().size()
                            + " saved region shortcut(s) kept"
                    : guideRegions.size() + " guide-linked region(s) saved";
            status.setText("Saved defaults: " + regionStatus
                    + ", automatic names and combined-mask choice for new reviews");
        } catch (final IllegalArgumentException error) {
            status.setText(error.getMessage());
        }
    }

    private void resetRoiEditorDefaults() {
        defaultsPreferences.reset();
        savedDefaults = defaultsPreferences.load();
        refreshQuickRegionButtons();
        status.setText("Saved defaults cleared. Current ROIs and selections stay as they are.");
    }

    private void refreshSuggestedRoiName() {
        final String regionAcronym = model == null ? "ROI"
                : model.selectedAtlasRegion()
                        .map(SelectedAtlasRegion::acronym).orElse("ROI");
        final ReviewerRoiSide side = Objects.requireNonNull(
                defaultSide.get(), "defaultSide returned null");
        final int channel = imageScopeController == null ? 1
                : imageScopeController.registrationInput().channel();
        final String suggestion = ManualRoiNaming.suggestion(
                session.snapshot().sectionId(), channel, regionAcronym, side);
        final String unique = ManualRoiNaming.uniqueSuggestion(suggestion,
                session.snapshot().rois().stream()
                        .map(ReviewerRoi::name).toList());
        suggestedRoiName.setText("Suggested: " + unique);
        suggestedRoiName.setToolTipText(unique);
    }

    private void refreshQuickRegionButtons() {
        quickRegionButtons.removeAll();
        if (imageScopeController == null) {
            quickRegionButtons.revalidate();
            quickRegionButtons.repaint();
            return;
        }
        final ReviewDefaultsPreferences.Snapshot saved =
                defaultsPreferences.load();
        final List<String> acronyms = saved.saved()
                && !saved.regionAcronyms().isEmpty()
                ? saved.regionAcronyms()
                : ReviewDefaultsPreferences.QUICK_REGION_ACRONYMS;
        for (final String acronym : acronyms) {
            imageScopeController.resolveExactAtlasRegion(acronym)
                    .ifPresent(region -> {
                        final JButton button = new JButton(region.acronym());
                        button.setName("manualRoiQuickRegion_"
                                + region.acronym().replaceAll(
                                        "[^A-Za-z0-9_-]", "_"));
                        button.setToolTipText(region.displayName());
                        button.addActionListener(event -> {
                            try {
                                imageScopeController
                                        .selectAtlasRegionExactAcronym(
                                                region.acronym());
                            } catch (final RuntimeException error) {
                                showError(this, "Atlas guide not selected",
                                        rootMessage(error));
                            }
                        });
                        quickRegionButtons.add(button);
                    });
        }
        quickRegionButtons.revalidate();
        quickRegionButtons.repaint();
    }

    static List<List<Point2D>> selectedRegionLoops(
            final int[] annotationIds,
            final int width,
            final int height,
            final IntPredicate includedLabel,
            final ReviewerRoiSide side) {
        Objects.requireNonNull(annotationIds, "annotationIds");
        Objects.requireNonNull(includedLabel, "includedLabel");
        Objects.requireNonNull(side, "side");
        if (width <= 0 || height <= 0
                || (long) width * height != annotationIds.length) {
            throw new IllegalArgumentException(
                    "Atlas annotation dimensions do not match the label data");
        }
        final boolean[] selected = new boolean[annotationIds.length];
        final double middle = (width - 1.0) * 0.5;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final boolean sideMatches = switch (side) {
                    case LEFT -> x <= middle;
                    case RIGHT -> x >= middle;
                    case BILATERAL, UNKNOWN -> true;
                };
                final int index = y * width + x;
                selected[index] = sideMatches
                        && includedLabel.test(annotationIds[index]);
            }
        }
        return SelectedAtlasContour.extractExteriorLoops(
                selected, width, height, true);
    }

    /**
     * Keeps all mapped rings intact. Shapes that fit keep their current
     * atlas-projected position; off-frame shapes move as a unit, and shapes
     * larger than the source frame shrink uniformly before being centred.
     */
    static List<List<Point2D>> fitLoopsToSource(
            final List<List<Point2D>> sourceLoops,
            final int sourceWidth,
            final int sourceHeight) {
        Objects.requireNonNull(sourceLoops, "sourceLoops");
        if (sourceWidth < 2 || sourceHeight < 2 || sourceLoops.isEmpty()) {
            throw new IllegalArgumentException(
                    "A placeable region needs a non-empty outline and an image at least 2 by 2 pixels");
        }
        final List<List<Point2D>> loops = sourceLoops.stream().map(loop -> {
            final List<Point2D> checked = List.copyOf(
                    Objects.requireNonNull(loop, "source loop"));
            if (checked.size() < 3 || checked.stream().anyMatch(point ->
                    point == null || !Double.isFinite(point.x())
                            || !Double.isFinite(point.y()))) {
                throw new IllegalArgumentException(
                        "Every placed atlas outline needs at least three finite points");
            }
            return checked;
        }).toList();
        final List<Point2D> points = loops.stream().flatMap(List::stream)
                .toList();
        final double minimumX = points.stream().mapToDouble(Point2D::x)
                .min().orElseThrow();
        final double maximumX = points.stream().mapToDouble(Point2D::x)
                .max().orElseThrow();
        final double minimumY = points.stream().mapToDouble(Point2D::y)
                .min().orElseThrow();
        final double maximumY = points.stream().mapToDouble(Point2D::y)
                .max().orElseThrow();
        final double width = maximumX - minimumX;
        final double height = maximumY - minimumY;
        if (!(width > 0.0) || !(height > 0.0)) {
            throw new IllegalArgumentException(
                    "The selected atlas region has no placeable area");
        }
        final double maximumSourceX = sourceWidth - 1.0;
        final double maximumSourceY = sourceHeight - 1.0;
        final double margin = Math.min(1e-7,
                Math.min(maximumSourceX, maximumSourceY) * 1e-8);
        final double availableWidth = maximumSourceX - 2.0 * margin;
        final double availableHeight = maximumSourceY - 2.0 * margin;
        double scale = Math.min(1.0, Math.min(
                availableWidth / width, availableHeight / height));
        if (!Double.isFinite(scale) || scale <= 0.0) {
            throw new IllegalArgumentException(
                    "The selected atlas region is too large to fit in this image");
        }
        if (scale < 1.0) {
            // Stay a tiny amount inside the pixel-centre domain after floating
            // point transform arithmetic, without visibly changing the fit.
            scale *= 1.0 - 1e-10;
        }
        final double scaledMinimumX;
        final double scaledMaximumX;
        final double scaledMinimumY;
        final double scaledMaximumY;
        if (scale < 1.0) {
            final double centreX = (minimumX + maximumX) * 0.5;
            final double centreY = (minimumY + maximumY) * 0.5;
            scaledMinimumX = centreX + (minimumX - centreX) * scale;
            scaledMaximumX = centreX + (maximumX - centreX) * scale;
            scaledMinimumY = centreY + (minimumY - centreY) * scale;
            scaledMaximumY = centreY + (maximumY - centreY) * scale;
        } else {
            scaledMinimumX = minimumX;
            scaledMaximumX = maximumX;
            scaledMinimumY = minimumY;
            scaledMaximumY = maximumY;
        }
        final boolean withinSource = scaledMinimumX >= 0.0
                && scaledMaximumX <= maximumSourceX
                && scaledMinimumY >= 0.0
                && scaledMaximumY <= maximumSourceY;
        if (withinSource) {
            if (scale == 1.0) return loops;
        }
        final boolean overlapsSource = scaledMaximumX >= 0.0
                && scaledMinimumX <= maximumSourceX
                && scaledMaximumY >= 0.0
                && scaledMinimumY <= maximumSourceY;
        final double translateX;
        final double translateY;
        if (scale < 1.0 || !overlapsSource) {
            translateX = (maximumSourceX - scaledMaximumX
                    - scaledMinimumX) * 0.5;
            translateY = (maximumSourceY - scaledMaximumY
                    - scaledMinimumY) * 0.5;
        } else {
            translateX = fitTranslation(scaledMinimumX,
                    scaledMaximumX, maximumSourceX, margin);
            translateY = fitTranslation(scaledMinimumY,
                    scaledMaximumY, maximumSourceY, margin);
        }
        final double centreX = (minimumX + maximumX) * 0.5;
        final double centreY = (minimumY + maximumY) * 0.5;
        final double finalScale = scale;
        return loops.stream()
                .map(loop -> loop.stream()
                        .map(point -> new Point2D(
                                centreX + (point.x() - centreX) * finalScale
                                        + translateX,
                                centreY + (point.y() - centreY) * finalScale
                                        + translateY))
                        .toList())
                .toList();
    }

    private static double fitTranslation(
            final double minimum,
            final double maximum,
            final double extent,
            final double margin) {
        if (minimum < 0.0) return margin - minimum;
        if (maximum > extent) return extent - margin - maximum;
        return 0.0;
    }

    private static List<List<Point2D>> loopsForSide(
            final SelectedAtlasContour contour,
            final ReviewerRoiSide side) {
        if (side == ReviewerRoiSide.BILATERAL
                || side == ReviewerRoiSide.UNKNOWN) {
            return contour.orderedExteriorLoops();
        }
        final double middle = (contour.width() - 1.0) * 0.5;
        return contour.orderedExteriorLoops().stream().filter(loop -> {
            final double centre = loop.stream().mapToDouble(Point2D::x)
                    .average().orElse(middle);
            return side == ReviewerRoiSide.LEFT
                    ? centre < middle : centre > middle;
        }).toList();
    }

    static List<List<Point2D>> resampleLoops(
            final List<List<Point2D>> loops,
            final int totalPoints) {
        final List<List<Point2D>> eligible = loops.stream()
                .filter(loop -> loop.size() >= 3)
                .sorted(Comparator.comparingDouble(
                        ManualRoiEditorPanel::perimeter).reversed())
                .toList();
        if (eligible.isEmpty() || totalPoints < 3 * eligible.size()) {
            throw new IllegalArgumentException(
                    "Not enough guide vertices for all contour components");
        }
        final int current = eligible.stream().mapToInt(List::size).sum();
        if (totalPoints <= current) {
            return ReviewerRoiVertexReducer.reduceLoops(
                    eligible, totalPoints);
        }
        final int[] counts = new int[eligible.size()];
        java.util.Arrays.fill(counts, 3);
        final double totalLength = eligible.stream()
                .mapToDouble(ManualRoiEditorPanel::perimeter).sum();
        for (int assigned = 3 * eligible.size(); assigned < totalPoints;
                assigned++) {
            int best = 0;
            double bestDeficit = Double.NEGATIVE_INFINITY;
            for (int index = 0; index < eligible.size(); index++) {
                final double ideal = totalPoints
                        * perimeter(eligible.get(index)) / totalLength;
                final double deficit = ideal - counts[index];
                if (deficit > bestDeficit) {
                    best = index;
                    bestDeficit = deficit;
                }
            }
            counts[best]++;
        }
        final List<List<Point2D>> result = new ArrayList<>();
        for (int index = 0; index < eligible.size(); index++) {
            result.add(resample(eligible.get(index), counts[index]));
        }
        return List.copyOf(result);
    }

    private static List<Point2D> resample(
            final List<Point2D> loop,
            final int count) {
        final double length = perimeter(loop);
        final List<Point2D> result = new ArrayList<>();
        int edge = 0;
        double traversed = 0;
        double edgeLength = distance(loop.get(0), loop.get(1 % loop.size()));
        for (int sample = 0; sample < count; sample++) {
            final double target = sample * length / count;
            while (traversed + edgeLength < target
                    && edge + 1 < loop.size()) {
                traversed += edgeLength;
                edge++;
                edgeLength = distance(loop.get(edge),
                        loop.get((edge + 1) % loop.size()));
            }
            final Point2D start = loop.get(edge);
            final Point2D end = loop.get((edge + 1) % loop.size());
            final double fraction = edgeLength <= 1e-12 ? 0
                    : (target - traversed) / edgeLength;
            result.add(new Point2D(start.x()
                    + fraction * (end.x() - start.x()), start.y()
                    + fraction * (end.y() - start.y())));
        }
        return List.copyOf(result);
    }

    private static double perimeter(final List<Point2D> loop) {
        double length = 0;
        for (int index = 0; index < loop.size(); index++) {
            length += distance(loop.get(index),
                    loop.get((index + 1) % loop.size()));
        }
        return length;
    }

    private static double distance(final Point2D first,
            final Point2D second) {
        return Math.hypot(second.x() - first.x(),
                second.y() - first.y());
    }

    private Point2D clampSource(final Point2D point) {
        return new Point2D(Math.max(0,
                Math.min(mapping.sourceWidth() - 1.0, point.x())),
                Math.max(0,
                        Math.min(mapping.sourceHeight() - 1.0, point.y())));
    }

    private void sendToRoiManager() {
        final ReviewerRoi roi = activeRoi().orElse(null);
        if (roi == null || !roi.finished()) {
            showError(this, "ROI Manager",
                    "Select a finished reviewer ROI first.");
            return;
        }
        final Area area = new Area();
        for (final ReviewerRoiPart part : roi.parts()) {
            final Area polygon = new Area(path(part));
            if (part.operation() == RoiPartOperation.ADD) {
                area.add(polygon);
            } else {
                area.subtract(polygon);
            }
        }
        final ShapeRoi shape = new ShapeRoi(area);
        shape.setName(roi.name());
        RoiManager manager = RoiManager.getInstance2();
        if (manager == null) {
            manager = new RoiManager();
        }
        manager.addRoi(shape);
        status.setText("Sent '" + roi.name()
                + "' to Fiji ROI Manager in source coordinates");
    }

    private void importFromRoiManager() {
        if (closed || importWorker != null) return;
        if (displayGeometryBlocked) {
            status.setText("Return to the alignment plane before importing ROIs.");
            return;
        }
        final RoiManager manager = RoiManager.getInstance2();
        if (manager == null) {
            showError(this, "ROI Manager",
                    "Open Fiji ROI Manager and select one or more polygon ROIs first.");
            return;
        }
        final Roi[] all = manager.getRoisAsArray();
        final Roi[] selected = FijiRoiImport.selectedOnly(all, manager.getSelectedIndexes());
        if (all.length == 0) {
            showError(this, "ROI Manager", "ROI Manager is empty.");
            return;
        }
        final String[] choices = selected.length == 0
                ? new String[]{"Import all " + all.length + " ROIs", "Cancel"}
                : new String[]{"Import " + selected.length + " selected ROIs",
                    "Import all " + all.length + " ROIs", "Cancel"};
        final int choice = JOptionPane.showOptionDialog(this,
                "Choose which Fiji ROIs to copy. They must belong to this image: "
                + mapping.sourceWidth() + " × " + mapping.sourceHeight() + " pixels.\n"
                + "Plain rectangles and unsmoothed area polygons are checked before import.\n"
                + "Unsupported shapes or different masks are rejected; existing ROIs are kept.\n"
                + "Image bounds alone cannot verify which image an ROI came from.",
                "Import source-coordinate Fiji ROIs", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
        if (choice < 0 || choice == choices.length - 1) return;
        final Roi[] chosen = selected.length > 0 && choice == 0 ? selected : all;
        final Roi[] captured = java.util.Arrays.stream(chosen)
                .map(roi -> (Roi) roi.clone()).toArray(Roi[]::new);
        startRoiImport(captured, defaultSide.get());
    }

    void startRoiImport(final Roi[] captured, final ReviewerRoiSide side) {
        if (closed || importWorker != null) return;
        final long token = ++importGeneration;
        final long revision = session.snapshot().revision();
        final var cancellation = new java.util.concurrent.atomic.AtomicBoolean();
        importCancellation = cancellation;
        importProgress.setValue(0);
        importProgress.setString("Checking " + captured.length + " ROI(s) · 0%");
        importStatus.setVisible(true);
        selectionControls.revalidate();
        status.setText("Checking the complete import. Existing ROI geometry stays unchanged.");
        importWorker = new SwingWorker<>() {
            @Override protected List<ReviewerRoiSession.CompletedImport> doInBackground() {
                return FijiRoiImport.prepare(captured, mapping.sourceWidth(),
                        mapping.sourceHeight(), side, cancellation::get,
                        percent -> SwingUtilities.invokeLater(() -> {
                            if (!closed && !cancellation.get() && token == importGeneration) {
                                importProgress.setValue(percent);
                                importProgress.setString("Checking ROI masks · " + percent + "%");
                            }
                        }));
            }
            @Override protected void done() {
                if (closed || token != importGeneration) return;
                importWorker = null;
                importStatus.setVisible(false);
                selectionControls.revalidate();
                try {
                    final var prepared = get();
                    if (cancellation.get()) throw new java.util.concurrent.CancellationException();
                    if (displayGeometryBlocked || session.snapshot().revision() != revision) {
                        status.setText("ROIs or the viewed plane changed during import. Nothing was installed; start the import again.");
                        return;
                    }
                    final int imported = session.importCompletedBatch(prepared).size();
                    status.setText("Imported " + imported + " ROI(s) with identical Fiji masks. One ROI Undo restores the previous editor.");
                } catch (Exception error) {
                    status.setText(cancellation.get() || error instanceof java.util.concurrent.CancellationException
                            ? "ROI import cancelled. Existing ROIs are unchanged."
                            : "Import stopped: " + rootMessage(error));
                }
            }
        };
        importWorker.execute();
    }

    private void cancelImport() {
        if (importCancellation != null) importCancellation.set(true);
        if (importWorker != null) importWorker.cancel(false);
    }

    void closeBackgroundTasks() {
        closed = true;
        importGeneration++;
        cancelImport();
        exportGeneration++;
        if (exportCancellation != null) {
            exportCancellation.requestCancellation();
        }
        updateCancelExportButton();
    }

    private static Path2D path(final ReviewerRoiPart part) {
        final Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (int index = 0; index < part.vertices().size(); index++) {
            final Point2D point = part.vertices().get(index).sourcePoint();
            if (index == 0) {
                path.moveTo(point.x(), point.y());
            } else {
                path.lineTo(point.x(), point.y());
            }
        }
        path.closePath();
        return path;
    }

    private Optional<ReviewerRoi> activeRoi() {
        return session.snapshot().activeRoi();
    }

    private void runEdit(final String title, final Runnable operation) {
        try {
            operation.run();
        } catch (final RuntimeException error) {
            showError(this, title, rootMessage(error));
        }
    }

    private static JPanel verticalPanel() {
        final JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    private static JPanel section(
            final String title,
            final Component... components) {
        final JPanel panel = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                final Dimension preferred = getPreferredSize();
                return new Dimension(Integer.MAX_VALUE, preferred.height);
            }
        };
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(title),
                BorderFactory.createEmptyBorder(3, 3, 3, 3)));
        for (final Component component : components) {
            component.setMaximumSize(new Dimension(Integer.MAX_VALUE,
                    Math.max(24, component.getPreferredSize().height)));
            if (component instanceof JComponent swingComponent) {
                swingComponent.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
            panel.add(component);
        }
        return panel;
    }

    private static JPanel row(final Component... components) {
        final JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 2));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (final Component component : components) {
            row.add(component);
        }
        return row;
    }

    private static JTextArea text(final String value) {
        final JTextArea area = new JTextArea(value) {
            @Override public void scrollRectToVisible(final java.awt.Rectangle rectangle) {
                // Display-only status changes must not scroll the inspector.
            }
        };
        ((javax.swing.text.DefaultCaret) area.getCaret()).setUpdatePolicy(
                javax.swing.text.DefaultCaret.NEVER_UPDATE);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setEditable(false);
        area.setOpaque(false);
        area.setFocusable(false);
        area.setColumns(24);
        area.setBorder(BorderFactory.createEmptyBorder(2, 2, 4, 2));
        return area;
    }

    private static void showError(final Component owner,
            final String title, final String message) {
        JOptionPane.showMessageDialog(owner, message, title,
                JOptionPane.ERROR_MESSAGE);
    }

    private static String rootMessage(final Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() == null
                ? root.getClass().getSimpleName() : root.getMessage();
    }

    private record PointCountChoice(String label, int points) {
        private boolean automatic() {
            return points == 0;
        }

        private int resolve(
                final ReviewerRoi roi,
                final int sourceWidth,
                final int sourceHeight) {
            return automatic()
                    ? ReviewerRoiVertexReducer.automaticTarget(
                            roi, sourceWidth, sourceHeight)
                    : points;
        }

        private int resolve(
                final List<List<Point2D>> loops,
                final int sourceWidth,
                final int sourceHeight) {
            return automatic()
                    ? ReviewerRoiVertexReducer.automaticTarget(
                            loops, sourceWidth, sourceHeight)
                    : points;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final class RoiRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                final JList<?> list, final Object value, final int index,
                final boolean selected, final boolean focus) {
            final ReviewerRoi roi = (ReviewerRoi) value;
            final String state = roi.finished() ? "finished" : "drawing";
            final String export = roi.selectedForExport() ? "☑" : "☐";
            final JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, export + " " + roi.name() + "  ["
                            + roi.side().displayName() + "; " + state + "]",
                    index, selected, focus);
            if (!roi.visible() && !selected) {
                label.setForeground(Color.GRAY);
            }
            return label;
        }
    }
}
