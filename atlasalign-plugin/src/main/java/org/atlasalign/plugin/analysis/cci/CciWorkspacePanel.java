package org.atlasalign.plugin.analysis.cci;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.cci.CciGeometry;
import org.atlasalign.application.analysis.cci.CciMeasurements;
import org.atlasalign.application.analysis.cci.CciGeometry.Midline;
import org.atlasalign.application.analysis.cci.CciGeometry.MirrorMode;
import org.atlasalign.application.analysis.cci.CciGeometry.MirroredShape;
import org.atlasalign.application.analysis.cci.CciGeometry.Point;
import org.atlasalign.application.analysis.cci.CciGeometry.Polygon;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.application.analysis.cci.CciMeasurements.Compartment;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentGeometry;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentResult;
import org.atlasalign.application.analysis.cci.CciMeasurements.CciSection;
import org.atlasalign.application.analysis.cci.CciMeasurements.Side;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SamplingPlan;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionInput;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionState;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.Summary;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.AnatomyStatus;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.Draft;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.Document;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.GeometryData;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.SerialSection;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.plugin.analysis.AnalysisJob;

/** Retained CCI tracing and serial-section workspace, independent of alignment edits. */
public final class CciWorkspacePanel extends JPanel implements AutoCloseable {

    private enum DrawRole {
        NONE,
        REFERENCE,
        OBSERVED,
        ARTIFACT,
        CAVITY,
        MIDLINE,
        EDIT_MIRROR;
        @Override public String toString() { return switch (this) {
            case NONE -> "Choose a tracing tool";
            case REFERENCE -> "Reference · opposite side";
            case OBSERVED -> "Observed tissue · injured side";
            case ARTIFACT -> "Artifact · tear, fold or unreadable area";
            case CAVITY -> "Visible cavity (optional)";
            case MIDLINE -> "Midline · two points";
            case EDIT_MIRROR -> "Edit reflected outline";
        }; }
    }

    private enum DrawMode {
        POLYGON,
        RECTANGLE;
        @Override public String toString() { return this == POLYGON ? "Polygon · click vertices" : "Rectangle · click two corners"; }
    }

    private enum ImageCoverageChoice {
        CHOOSE("Choose image coverage"),
        BOTH_HEMISPHERES("Both hemispheres visible"),
        SINGLE_HEMISPHERE("One hemisphere only");

        private final String label;

        ImageCoverageChoice(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    static record GeometryDraft(Shape originalReference,
            MirroredShape referenceMirror, Shape observed,
            Shape artifactExclusions, Midline currentMidline,
            MirroredShape artifactMirror, Shape cavity) {
        static GeometryDraft empty() {
            return new GeometryDraft(null, null, null, Shape.empty(), null,
                    null, null);
        }
    }

    private record VertexAddress(boolean exclusion, int polygonIndex,
            int vertexIndex) {
    }

    private record Calculation(List<CompartmentResult> sections,
            List<Summary> summaries) {
    }

    private record SeriesInputRevision(List<SerialSection> sections,
            SamplingPlan plan) {
        private SeriesInputRevision {
            sections = List.copyOf(sections);
            Objects.requireNonNull(plan);
        }
    }

    private record PendingMirrorRebuild(Compartment compartment,
            Shape sourceReference, Midline midline,
            MirroredShape referenceMirror, Shape artifacts,
            MirroredShape artifactMirror) {
    }

    private record PendingTraceSuggestion(Compartment compartment,
            String sectionId, String sourcePixelSha256, Side injuredSide,
            GeometryDraft startingGeometry,
            CciInjuryTraceSuggester.Suggestion suggestion) {
    }

    private record SaveIssue(String message, JTextField field) {
    }

    private record RestoreCandidate(Draft draft,
            CciWorkspaceStore.UnfinishedRecoveryDraft recovery,
            Map<Compartment, GeometryData> savedGeometry) {
    }

    enum DirtyOpenChoice { SAVE_CURRENT, OPEN_WITHOUT_SAVING, CANCEL }

    static boolean shouldProceedWithDirtyOpen(DirtyOpenChoice choice,
            BooleanSupplier saveCurrent) {
        return switch (Objects.requireNonNull(choice, "choice")) {
            case SAVE_CURRENT -> Objects.requireNonNull(saveCurrent,
                    "saveCurrent").getAsBoolean();
            case OPEN_WITHOUT_SAVING -> true;
            case CANCEL -> false;
        };
    }

    private final Supplier<AnalysisJob> capture;
    private final Supplier<org.atlasalign.plugin.analysis.AlignmentPlaneContext> planeCapture;
    private final Runnable checkCuttingPlane;
    private CciPlaneReview planeReview = CciPlaneReview.unchecked();
    private final JComboBox<CciPlaneReview.Assessment> planeAssessment = new JComboBox<>(CciPlaneReview.Assessment.values());
    private final JLabel planeDescription = new JLabel();
    private final JLabel planeCaution = new JLabel();
    private final javax.swing.JTextArea planeWarning = new javax.swing.JTextArea(2, 45);
    private final javax.swing.JTextField planeNotes = new javax.swing.JTextField(18);
    private final JPanel planeDetails = new JPanel(new BorderLayout(3, 3));
    private final JButton planeDetailsToggle = button("Plane review details…", "cciPlaneDetailsToggle");
    private String lastPlaneWarning = "";
    private final SourcePixelReader source;
    private final CciWorkspaceStore store = new CciWorkspaceStore();
    private final EnumMap<Compartment, GeometryDraft> geometry =
            new EnumMap<>(Compartment.class);
    private final Deque<EnumMap<Compartment, GeometryDraft>> undo =
            new ArrayDeque<>();
    private final Deque<EnumMap<Compartment, GeometryDraft>> redo = new ArrayDeque<>();
    private final Deque<List<SerialSection>> seriesUndo = new ArrayDeque<>();
    private final Deque<List<SerialSection>> seriesRedo = new ArrayDeque<>();
    private final Map<String, CciWorkspaceStore.TraceDraft> traceDrafts = new java.util.LinkedHashMap<>();
    private Compartment drawingCompartment = Compartment.HEMISPHERE;
    private boolean restoring;
    private final javax.swing.JProgressBar progress = new javax.swing.JProgressBar(0, 100);
    private long started;
    private final javax.swing.Timer elapsed = new javax.swing.Timer(200, e -> {
        progress.setString(progress.getValue() + "% · " + String.format(java.util.Locale.ROOT, "%.1f s", (System.nanoTime() - started) / 1e9));
    });
    private final List<SerialSection> serialSections = new ArrayList<>();
    private final JTextField animalId = field("cciAnimalId", 14);
    private final JTextField sectionId = field("cciSectionId", 14);
    private final JSpinner order = new JSpinner(new javax.swing.SpinnerNumberModel(1, 1, 1_000_000, 1));
    private final JComboBox<Side> injuredSide = new JComboBox<>(Side.values());
    private final JComboBox<Compartment> compartment = new JComboBox<>(Compartment.values());
    private final JComboBox<SectionState> entryState = new JComboBox<>(SectionState.values());
    private final JTextField sectionPosition = field("cciSectionPositionUm", 10);
    private final JTextField opticalZStep = field("cciOpticalZStepUm", 10);
    private final JTextField cutThickness = field("cciCutThicknessUm", 10);
    private final JTextField interval = field("cciIntervalUm", 10);
    private final JComboBox<CciSeriesMeasurements.Method> samplingMethod =
            new JComboBox<>(CciSeriesMeasurements.Method.values());
    private final JCheckBox completeCoverage = new JCheckBox(
            "Reviewed series coverage is complete");
    private final JCheckBox anatomyReviewed = new JCheckBox(
            "Boundary reviewed");
    private final JComboBox<AnatomyStatus> anatomyStatus =
            new JComboBox<>(AnatomyStatus.values());
    private final JComboBox<AnalysisRoi> roiChoice = new JComboBox<>();
    private final JComboBox<DrawRole> drawRole = new JComboBox<>(new DrawRole[] {
            DrawRole.NONE, DrawRole.REFERENCE, DrawRole.OBSERVED,
            DrawRole.ARTIFACT, DrawRole.CAVITY, DrawRole.MIDLINE,
            DrawRole.EDIT_MIRROR});
    private final JComboBox<DrawMode> drawMode = new JComboBox<>(DrawMode.values());
    private final JComboBox<ImageCoverageChoice> traceCoverage =
            new JComboBox<>(ImageCoverageChoice.values());
    private final JComboBox<CciInjuryTraceSuggester.ImageSide> injuredImageSide =
            new JComboBox<>(new CciInjuryTraceSuggester.ImageSide[] {
                    null, CciInjuryTraceSuggester.ImageSide.LEFT,
                    CciInjuryTraceSuggester.ImageSide.RIGHT});
    private final JComboBox<RoiPartOperation> polygonOperation =
            new JComboBox<>(RoiPartOperation.values());
    private final JLabel status = new JLabel("Review each outline before measuring.");
    private final JLabel sourceLabel = new JLabel();
    private final JLabel calibrationLabel = new JLabel();
    private final JLabel saveReadinessLabel = new JLabel();
    private final JLabel geometryContextLabel = new JLabel();
    private final JLabel toolHint = new JLabel("Choose a drawing action to begin.");
    private final JLabel sectionResultState = new JLabel("No area results calculated for this workspace.");
    private final JLabel seriesResultState = new JLabel("No serial summary calculated for this section list.");
    private final CciCanvas canvas = new CciCanvas();
    private final DefaultTableModel sectionModel = readOnlyModel(
            "Section", "Order", "State", "Position (µm)", "Side", "Anatomy");
    private final JTable sectionTable = new JTable(sectionModel);
    private final DefaultTableModel resultModel = readOnlyModel(
            "Animal", "Section", "Order", "Compartment",
            "Reference area mm²", "Observed area mm²",
            "Signed difference mm²", "Missing in mirror mm²",
            "Excluded px", "Cavity area mm²", "Warnings");
    private final JTable resultTable = new JTable(resultModel);
    private final JPanel sectionResultPanel = new JPanel(new BorderLayout(4, 3));
    private final DefaultTableModel seriesModel = readOnlyModel(
            "Animal", "Injured side", "Compartment", "Method", "Status",
            "Measured / expected", "Missing", "Unusable", "Order gaps",
            "Adjacent pairs", "Endpoint convention", "Reference area mm²",
            "Observed area mm²", "Paired difference mm²",
            "Missing in mirror mm²", "Reference mm³", "Spared mm³",
            "Paired difference mm³", "Missing in mirror mm³",
            "Available adjacent-span reference mm³",
            "Available adjacent-span spared mm³",
            "Available adjacent-span signed difference mm³",
            "Available adjacent-span missing in mirror mm³", "Warnings");
    private final JTable seriesTable = new JTable(seriesModel);
    private final JPanel serialTables = new JPanel(new java.awt.GridBagLayout());
    private final JScrollPane serialSummaryScroll = serialTableScroll(seriesTable, 1);
    private final JButton finishPolygonAction = button("Finish polygon", "cciFinishPolygon");
    private final JButton cancelDrawingAction = button("Cancel current drawing", "cciCancelDrawing");
    private final JButton undoAction = button("Undo", "cciUndo");
    private final JButton redoAction = button("Redo", "cciRedo");
    private final JButton undoSeriesAction = button("Undo series", "cciUndoSeries");
    private final JButton redoSeriesAction = button("Redo series", "cciRedoSeries");
    private final JButton replaceSectionAction = button(
            "Replace selected", "cciReplaceSection");
    private final JButton generateMirrorAction = button("Generate / refresh mirror", "cciGenerateMirror");
    private final JButton applyMirrorRebuildAction = button("Apply rebuild", "cciApplyMirrorRebuild");
    private final JButton cancelMirrorRebuildAction = button("Cancel preview", "cciCancelMirrorRebuild");
    private final JButton suggestInjuryTracesAction = button(
            "Suggest injury traces…", "cciSuggestInjuryTraces");
    private final JButton applyTraceSuggestionAction = button(
            "Apply suggestion", "cciApplyTraceSuggestion");
    private final JButton replaceTraceSuggestionAction = button(
            "Replace target traces…", "cciReplaceTraceSuggestion");
    private final JButton cancelTraceSuggestionAction = button(
            "Cancel suggestion", "cciCancelTraceSuggestion");
    private final JLabel traceSuggestionStatus = new JLabel(
            "Choose image coverage to prepare an editable proposal.");
    private AnalysisJob base;
    private BufferedImage preview;
    private DrawRole activeRole = DrawRole.NONE;
    private DrawMode activeDrawMode = DrawMode.POLYGON;
    private RoiPartOperation activeOperation = RoiPartOperation.ADD;
    private final List<Point> pendingPoints = new ArrayList<>();
    private Point rectangleStart;
    private Point firstMidlinePoint;
    private VertexAddress selectedVertex;
    private AtomicBoolean cancellation;
    private SwingWorker<?, ?> worker;
    private boolean closed;
    private Document savedBaseline;
    private long generation;
    private PendingMirrorRebuild pendingMirrorRebuild;
    private PendingTraceSuggestion pendingTraceSuggestion;
    private boolean hasSectionResults;
    private boolean sectionResultsAreSerial;
    private boolean hasSeriesResults;
    private SeriesInputRevision seriesResultRevision;
    private String currentSeriesResultMessage;
    private String currentSerialAreaMessage;
    private String seriesStaleReason = "serial inputs changed";

    public CciWorkspacePanel(Supplier<AnalysisJob> capture,
            SourcePixelReader source) {
        this(capture, source, null, () -> capture.get().planeContext());
    }

    public CciWorkspacePanel(Supplier<AnalysisJob> capture, SourcePixelReader source,
            Runnable checkCuttingPlane, Supplier<org.atlasalign.plugin.analysis.AlignmentPlaneContext> planeCapture) {
        super(new BorderLayout(8, 8));
        this.checkCuttingPlane = checkCuttingPlane;
        this.planeCapture = Objects.requireNonNull(planeCapture);
        this.capture = Objects.requireNonNull(capture, "capture");
        this.source = Objects.requireNonNull(source, "source");
        base = Objects.requireNonNull(capture.get(), "captured analysis job");
        geometry.put(Compartment.HEMISPHERE, GeometryDraft.empty());
        geometry.put(Compartment.CORTEX, GeometryDraft.empty());
        initializeFields();
        initializeRois();
        buildUi();
        refreshPlaneReview();
        savedBaseline = currentDocument();
        initializePreview();
    }

    private void initializeFields() {
        animalId.setText(base.animalId());
        sectionId.setText(base.sectionId());
        final CalibrationMetadata calibration = base.source().metadata()
                .calibration();
        calibrationLabel.setText(org.atlasalign.plugin.analysis.ImageInputSummary.physicalScale(calibration));
        calibrationLabel.setToolTipText(org.atlasalign.plugin.analysis.ImageInputSummary.calibrationTooltip(calibration)
                + ". Distance between sampled sections is set separately in Serial sections.");
        sourceLabel.setText("Displayed image: channel " + base.selection().channels().get(0)
                .sourceChannel() + " · depth " + base.selection().firstSlice()
                + " · time " + base.selection().frame() + " · outlines stay in original image coordinates");
        order.setName("cciSectionOrder");
        injuredSide.setName("cciInjuredSide");
        compartment.setName("cciCompartment");
        entryState.setName("cciEntryState");
        interval.setText("");
        samplingMethod.setSelectedItem(CciSeriesMeasurements.Method.VARIABLE_POSITION_TRAPEZOID);
        samplingMethod.setName("cciSamplingMethod");
        completeCoverage.setName("cciCompleteCoverage");
        anatomyReviewed.setName("cciAnatomyReviewed");
        anatomyStatus.setName("cciAnatomyStatus");
        anatomyStatus.setSelectedItem(AnatomyStatus.NOT_ASSESSED);
        roiChoice.setName("cciSourceRoi");
        drawRole.setName("cciDrawRole");
        drawMode.setName("cciDrawMode");
        traceCoverage.setName("cciTraceCoverage");
        injuredImageSide.setName("cciInjuredImageSide");
        traceSuggestionStatus.setName("cciTraceSuggestionStatus");
        polygonOperation.setName("cciPolygonOperation");
        sectionTable.setName("cciSerialSections");
        resultTable.setName("cciSectionResults");
        seriesTable.setName("cciSeriesResults");
        canvas.setName("cciCanvas");
        status.setName("cciStatus");
        saveReadinessLabel.setName("cciSaveReadiness");
        geometryContextLabel.setName("cciGeometryContext");
        sectionResultState.setName("cciSectionResultState");
        seriesResultState.setName("cciSeriesResultState");
        final var labels = new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                setText(readableValue(value)); return this;
            }
        };
        for (var combo : List.of(injuredSide, compartment, entryState, anatomyStatus, polygonOperation)) combo.setRenderer(labels);
        injuredImageSide.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index,
                    boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index,
                        selected, focus);
                setText(value == null ? "Choose image side"
                        : value.toString());
                return this;
            }
        });
        traceCoverage.setToolTipText("Choose whether this input shows both hemispheres or a single hemisection. A single hemisection produces only the visible tissue outline.");
        injuredImageSide.setToolTipText("Displayed image side of the injury; this is separate from anatomical injured-side laterality above.");
        samplingMethod.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index,
                    boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index,
                        selected, focus);
                if (value == CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM) {
                    setText("Equal interval · interval × sum of sampled areas");
                } else if (value == CciSeriesMeasurements.Method.VARIABLE_POSITION_TRAPEZOID) {
                    setText("Recorded positions · adjacent trapezoids");
                }
                return this;
            }
        });
        injuredSide.addActionListener(event -> {
            if (!restoring) {
                invalidateMeasurement();
                clearPendingTraceSuggestion("Injured side changed; prepare a new suggestion.");
            }
            canvas.repaint();
        });
        traceCoverage.addActionListener(event -> updateTraceCoverage());
        injuredImageSide.addActionListener(event -> {
            if (!restoring) {
                clearPendingTraceSuggestion("Displayed injured side changed; prepare a new suggestion.");
                updateTraceActionState();
            }
        });
        compartment.addActionListener(event -> switchDrawing());
        drawMode.addActionListener(event -> switchDrawing());
        polygonOperation.addActionListener(event -> switchDrawing());
        drawRole.addActionListener(event -> switchDrawing());
        for (var field : List.of(animalId, sectionId, sectionPosition, opticalZStep, cutThickness)) {
            field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
                private void changed() {
                    if (!restoring) invalidateMeasurement();
                    refreshSaveReadiness();
                }
            });
        }
        samplingMethod.addActionListener(event -> {
            if (!restoring) markSeriesResultsStale("sampling method changed");
            refreshSeriesResultRevision();
            refreshSaveReadiness();
        });
        completeCoverage.addActionListener(event -> {
            if (!restoring) markSeriesResultsStale("coverage setting changed");
            refreshSeriesResultRevision();
        });
        interval.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { changed(); }
            private void changed() {
                if (!restoring) markSeriesResultsStale("section interval changed");
                refreshSeriesResultRevision();
                refreshSaveReadiness();
            }
        });
        refreshSaveReadiness();
        updateTraceCoverage();
    }

    private CciWorkspaceStore.TraceDraft traceDraft() {
        return new CciWorkspaceStore.TraceDraft(drawingCompartment, activeRole.name(), activeDrawMode.name(),
                activeOperation.name(), List.copyOf(pendingPoints), rectangleStart, firstMidlinePoint);
    }
    private static String traceKey(CciWorkspaceStore.TraceDraft d) {
        return d.compartment() + ":" + d.role() + ":" + d.mode() + ":" + d.operation();
    }

    private SaveIssue firstSaveIssue() {
        if (animalId.getText().isBlank()) return new SaveIssue("Animal ID is required", animalId);
        if (sectionId.getText().isBlank()) return new SaveIssue("Section ID is required", sectionId);
        try { optionalNumber(sectionPosition, "sampled section position", true); }
        catch (IllegalArgumentException error) { return new SaveIssue(error.getMessage(), sectionPosition); }
        try { optionalNumber(opticalZStep, "optical Z step", false); }
        catch (IllegalArgumentException error) { return new SaveIssue(error.getMessage(), opticalZStep); }
        try { optionalNumber(cutThickness, "cut-section thickness", false); }
        catch (IllegalArgumentException error) { return new SaveIssue(error.getMessage(), cutThickness); }
        if (samplingMethod.getSelectedItem() == CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM) {
            try { number(interval.getText(), "section interval", false); }
            catch (IllegalArgumentException error) { return new SaveIssue(error.getMessage(), interval); }
        }
        return null;
    }

    private void refreshSaveReadiness() {
        if (saveReadinessLabel == null) return;
        final SaveIssue issue = firstSaveIssue();
        saveReadinessLabel.setText(issue == null
                ? "Save ready · unknown section positions may remain blank"
                : "Save as unfinished recovery draft · " + issue.message() + (samplingMethod.getSelectedItem()
                        == CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM
                                ? " · Equal-interval mode needs a positive section interval"
                                : ""));
        saveReadinessLabel.setForeground(issue == null
                ? new Color(28, 90, 68) : new Color(150, 70, 0));
    }

    private void focusSaveIssue(SaveIssue issue) {
        if (issue == null) return;
        issue.field().requestFocusInWindow();
        issue.field().selectAll();
        status.setText("CCI save prerequisite: " + issue.message()
                + ". The unfinished recovery keeps all geometry and strokes until this is resolved.");
    }

    private void markSeriesResultsStale(String reason) {
        seriesStaleReason = reason;
        refreshSeriesResultRevision();
    }

    private void markSerialRecordsChanged(String reason) {
        seriesStaleReason = reason;
        refreshSeriesResultRevision();
    }

    private void refreshSeriesResultRevision() {
        if (!hasSeriesResults) return;
        boolean current = false;
        try {
            current = seriesResultRevision != null
                    && seriesResultRevision.sections().equals(serialSections)
                    && seriesResultRevision.plan().equals(samplingPlan());
        } catch (IllegalArgumentException invalidPlan) {
            // An incomplete equal-interval value is not the input that was measured.
        }
        if (current) {
            if (currentSeriesResultMessage != null) {
                seriesResultState.setText(currentSeriesResultMessage);
            }
            if (hasSectionResults && sectionResultsAreSerial
                    && currentSerialAreaMessage != null) {
                sectionResultState.setText(currentSerialAreaMessage);
            }
        } else {
            seriesResultState.setText("Historical serial result · "
                    + seriesStaleReason + ". Recalculate to show current coverage.");
            if (hasSectionResults && sectionResultsAreSerial) {
                sectionResultState.setText("Historical serial area detail · "
                        + seriesStaleReason + ". Recalculate to match the current section list.");
            }
        }
    }

    private void refreshGeometryContext() {
        if (geometryContextLabel == null || geometry.isEmpty()) return;
        final GeometryDraft draft = activeGeometry();
        final boolean referenceCurrent = draft.referenceMirror() != null
                && draft.originalReference() != null
                && draft.originalReference().equals(draft.referenceMirror().sourceGeometry())
                && (draft.currentMidline() == null
                        || draft.currentMidline().equals(draft.referenceMirror().midline()));
        final String mirrorState = pendingMirrorRebuild != null
                && pendingMirrorRebuild.compartment() == activeCompartment()
                        ? "preview ready · Apply or Cancel"
                        : referenceCurrent ? "current" : draft.referenceMirror() == null
                                ? "not generated" : "source or midline changed · preview before Apply";
        final Shape artifactSource = draft.artifactExclusions() == null
                ? Shape.empty() : draft.artifactExclusions();
        final boolean artifactCurrent = draft.artifactMirror() != null
                && artifactSource.equals(draft.artifactMirror().sourceGeometry())
                && (effectiveMidline(draft) == null
                        || effectiveMidline(draft).equals(draft.artifactMirror().midline()));
        final String artifactState = artifactCurrent ? "artifacts current"
                : "artifacts changed · refresh after review";
        final MirroredShape knownMirror = draft.referenceMirror() != null
                ? draft.referenceMirror() : draft.artifactMirror();
        final String scaleState = knownMirror != null
                ? knownMirror.mode() == MirrorMode.CALIBRATED_XY
                        ? "calibrated XY" : "pixel-space fallback"
                : "see source XY calibration above";
        final String reference = draft.originalReference() == null ? "not set" : "set";
        final String midline = draft.currentMidline() != null ? "two points set"
                : effectiveMidline(draft) != null ? "stored with saved mirror" : "not set";
        geometryContextLabel.setText("<html>Reference " + reference + " · midline " + midline
                + "<br/>Mirror " + mirrorState + " · " + artifactState
                + " · scale " + scaleState
                + "<br/>Serial spacing is set separately in Serial sections.</html>");
    }

    private void updateTraceActionState() {
        final boolean editable = !closed && worker == null;
        final boolean polygonRole = activeRole != DrawRole.NONE
                && activeRole != DrawRole.MIDLINE && activeRole != DrawRole.EDIT_MIRROR;
        finishPolygonAction.setEnabled(editable && polygonRole
                && activeDrawMode == DrawMode.POLYGON && pendingPoints.size() >= 3);
        cancelDrawingAction.setEnabled(editable && (activeRole != DrawRole.NONE
                || !pendingPoints.isEmpty() || rectangleStart != null
                || firstMidlinePoint != null || selectedVertex != null));
        undoAction.setEnabled(editable && !undo.isEmpty());
        redoAction.setEnabled(editable && !redo.isEmpty());
        final GeometryDraft draft = activeGeometry();
        generateMirrorAction.setEnabled(editable && draft.originalReference() != null
                && effectiveMidline(draft) != null);
        final boolean pendingForActive = pendingMirrorRebuild != null
                && pendingMirrorRebuild.compartment() == activeCompartment();
        applyMirrorRebuildAction.setEnabled(editable && pendingForActive);
        cancelMirrorRebuildAction.setEnabled(editable && pendingForActive);
        final ImageCoverageChoice coverageChoice = (ImageCoverageChoice)
                traceCoverage.getSelectedItem();
        final boolean coverageChosen = coverageChoice != null
                && coverageChoice != ImageCoverageChoice.CHOOSE;
        final boolean bilateralChoice = coverageChoice
                == ImageCoverageChoice.BOTH_HEMISPHERES;
        final boolean hasImageSide = injuredImageSide.getSelectedItem()
                instanceof CciInjuryTraceSuggester.ImageSide;
        final boolean noPendingStroke = pendingPoints.isEmpty()
                && rectangleStart == null && firstMidlinePoint == null;
        suggestInjuryTracesAction.setEnabled(editable && preview != null
                && coverageChosen && (!bilateralChoice || hasImageSide)
                && activeRole == DrawRole.NONE && noPendingStroke);
        final boolean suggestionForActive = pendingTraceSuggestion != null
                && pendingTraceSuggestion.compartment() == activeCompartment();
        final boolean replacesExisting = suggestionForActive
                && suggestionTargetsExisting(activeGeometry(),
                        pendingTraceSuggestion.suggestion());
        final boolean canInstall = activeRole == DrawRole.NONE
                && noPendingStroke;
        applyTraceSuggestionAction.setEnabled(editable
                && suggestionForActive && !replacesExisting && canInstall);
        replaceTraceSuggestionAction.setEnabled(editable
                && suggestionForActive && replacesExisting && canInstall);
        cancelTraceSuggestionAction.setEnabled(editable
                && suggestionForActive);
    }

    private void updateTraceCoverage() {
        if (restoring) {
            return;
        }
        final ImageCoverageChoice choice = (ImageCoverageChoice)
                traceCoverage.getSelectedItem();
        final boolean bilateral = choice
                == ImageCoverageChoice.BOTH_HEMISPHERES;
        injuredImageSide.setEnabled(bilateral);
        if (!bilateral && injuredImageSide.getSelectedItem() != null) {
            injuredImageSide.setSelectedItem(null);
        }
        clearPendingTraceSuggestion("Image coverage changed; prepare a new suggestion.");
        updateTraceActionState();
    }

    private void clearPendingTraceSuggestion(String message) {
        if (pendingTraceSuggestion != null) {
            pendingTraceSuggestion = null;
            traceSuggestionStatus.setText(message);
            traceSuggestionStatus.setToolTipText(null);
            canvas.repaint();
        }
    }

    static boolean suggestionTargetsExisting(GeometryDraft current,
            CciInjuryTraceSuggester.Suggestion suggestion) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(suggestion, "suggestion");
        if (hasGeometry(current.observed())) {
            return true;
        }
        if (suggestion.coverage()
                == CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE) {
            return hasGeometry(current.originalReference())
                    || current.referenceMirror() != null
                    || current.currentMidline() != null;
        }
        return false;
    }

    static GeometryDraft withAcceptedSuggestion(GeometryDraft current,
            CciInjuryTraceSuggester.Suggestion suggestion,
            boolean replaceExisting) {
        if (suggestionTargetsExisting(current, suggestion)
                && !replaceExisting) {
            throw new IllegalStateException(
                    "Existing target traces require an explicit replace action");
        }
        if (suggestion.coverage()
                == CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE) {
            return new GeometryDraft(suggestion.referenceSource(),
                    suggestion.mirroredReference(), suggestion.observed(),
                    current.artifactExclusions(),
                    suggestion.proposedMidline(), current.artifactMirror(),
                    current.cavity());
        }
        return new GeometryDraft(current.originalReference(),
                current.referenceMirror(), suggestion.observed(),
                current.artifactExclusions(), current.currentMidline(),
                current.artifactMirror(), current.cavity());
    }

    private static boolean hasGeometry(Shape shape) {
        return shape != null && !shape.isEmpty();
    }

    private void suggestInjuryTraces() {
        if (preview == null) {
            status.setText("The source preview is not ready yet.");
            return;
        }
        if (activeRole != DrawRole.NONE || !pendingPoints.isEmpty()
                || rectangleStart != null || firstMidlinePoint != null) {
            status.setText("Finish or cancel the current drawing before preparing a tissue proposal.");
            return;
        }
        final ImageCoverageChoice choice = (ImageCoverageChoice)
                traceCoverage.getSelectedItem();
        if (choice == null || choice == ImageCoverageChoice.CHOOSE) {
            status.setText("Choose whether both hemispheres or one hemisphere are visible.");
            return;
        }
        final CciInjuryTraceSuggester.Coverage coverage = choice
                == ImageCoverageChoice.BOTH_HEMISPHERES
                        ? CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE
                        : CciInjuryTraceSuggester.Coverage.SINGLE_HEMISPHERE;
        final CciInjuryTraceSuggester.ImageSide sourceSide =
                (CciInjuryTraceSuggester.ImageSide) injuredImageSide
                        .getSelectedItem();
        if (coverage == CciInjuryTraceSuggester.Coverage.BOTH_HEMISPHERES_VISIBLE
                && sourceSide == null) {
            status.setText("Choose the injured side as it appears in the image. This is separate from anatomical laterality.");
            return;
        }
        try {
            ensureCurrentSource();
            verifySourcePixels();
        } catch (RuntimeException error) {
            status.setText(rootMessage(error));
            return;
        }

        final long token = ++generation;
        final AtomicBoolean stop = new AtomicBoolean();
        cancellation = stop;
        final BufferedImage capturedPreview = preview;
        final Compartment capturedCompartment = activeCompartment();
        final Side capturedInjuredSide = (Side) injuredSide.getSelectedItem();
        final GeometryDraft startingGeometry = activeGeometry();
        final Midline midline = effectiveMidline(startingGeometry);
        final CalibrationMetadata calibration = base.source().metadata()
                .calibration();
        setBusy(true);
        status.setText("Preparing an editable tissue proposal from the display preview…");
        worker = new SwingWorker<CciInjuryTraceSuggester.Suggestion, Void>() {
            @Override
            protected CciInjuryTraceSuggester.Suggestion doInBackground() {
                return CciInjuryTraceSuggester.suggest(capturedPreview,
                        base.source().metadata().width(),
                        base.source().metadata().height(), coverage,
                        sourceSide, midline, calibration, stop::get);
            }

            @Override
            protected void done() {
                if (closed || generation != token) {
                    return;
                }
                worker = null;
                setBusy(false);
                try {
                    verifySourcePixels();
                    final CciInjuryTraceSuggester.Suggestion suggestion = get();
                    if (!sourceStillCurrent()
                            || capturedCompartment != activeCompartment()
                            || capturedInjuredSide != injuredSide.getSelectedItem()
                            || !startingGeometry.equals(activeGeometry())) {
                        traceSuggestionStatus.setText("The section or traces changed while the suggestion was being prepared. Start a new proposal.");
                        pendingTraceSuggestion = null;
                        return;
                    }
                    pendingTraceSuggestion = new PendingTraceSuggestion(
                            capturedCompartment, base.sectionId(),
                            base.source().pixelSha256(), capturedInjuredSide,
                            startingGeometry, suggestion);
                    final String headline = coverage
                            == CciInjuryTraceSuggester.Coverage.SINGLE_HEMISPHERE
                                    ? "Visible-tissue proposal ready; no reference or midline was inferred."
                                    : "Bilateral proposal ready; inspect the estimated line and both outlines.";
                    traceSuggestionStatus.setText(headline);
                    traceSuggestionStatus.setToolTipText(String.join("\n",
                            suggestion.notices()));
                    status.setText("Suggestion preview only. Choose Apply suggestion, Replace target traces, or Cancel.");
                    canvas.repaint();
                    updateTraceActionState();
                } catch (Exception error) {
                    pendingTraceSuggestion = null;
                    traceSuggestionStatus.setText("No proposal was prepared.");
                    traceSuggestionStatus.setToolTipText(null);
                    status.setText("Trace suggestion unavailable: "
                            + rootMessage(error));
                    canvas.repaint();
                }
            }
        };
        worker.execute();
    }

    private void applyTraceSuggestion(boolean replaceExisting) {
        final PendingTraceSuggestion pending = pendingTraceSuggestion;
        if (pending == null || pending.compartment() != activeCompartment()) {
            status.setText("Choose the compartment with the pending suggestion first.");
            return;
        }
        if (activeRole != DrawRole.NONE || !pendingPoints.isEmpty()
                || rectangleStart != null || firstMidlinePoint != null) {
            status.setText("Finish or cancel the current drawing before applying the suggestion.");
            return;
        }
        if (!pending.sectionId().equals(base.sectionId())
                || !pending.sourcePixelSha256().equals(
                        base.source().pixelSha256())
                || pending.injuredSide() != injuredSide.getSelectedItem()
                || !pending.startingGeometry().equals(activeGeometry())
                || !sourceStillCurrent()) {
            pendingTraceSuggestion = null;
            traceSuggestionStatus.setText("The image, section, side, or manual traces changed. Prepare a new suggestion.");
            status.setText("The pending suggestion is stale and was not applied.");
            canvas.repaint();
            updateTraceActionState();
            return;
        }
        try {
            verifySourcePixels();
            final GeometryDraft updated = withAcceptedSuggestion(
                    activeGeometry(), pending.suggestion(), replaceExisting);
            pushUndo();
            pendingTraceSuggestion = null;
            updateActive(updated);
            activateRole(DrawRole.NONE);
            traceSuggestionStatus.setText(replaceExisting
                    ? "Suggestion replaced the selected target traces. Undo restores them."
                    : "Suggestion added to empty target roles. Review and edit before measuring.");
            traceSuggestionStatus.setToolTipText(String.join("\n",
                    pending.suggestion().notices()));
            status.setText("Editable tissue geometry installed. It is not an accepted injury measurement.");
            canvas.repaint();
        } catch (RuntimeException error) {
            status.setText("Suggestion was not applied: " + rootMessage(error));
        }
    }

    private void cancelTraceSuggestion() {
        pendingTraceSuggestion = null;
        traceSuggestionStatus.setText("Suggestion canceled; existing geometry is unchanged.");
        traceSuggestionStatus.setToolTipText(null);
        canvas.repaint();
        updateTraceActionState();
    }

    private void switchDrawing() {
        if (restoring) return;
        traceDrafts.put(traceKey(traceDraft()), traceDraft());
        drawingCompartment = activeCompartment();
        activeRole = (DrawRole) drawRole.getSelectedItem();
        activeDrawMode = (DrawMode) drawMode.getSelectedItem();
        activeOperation = (RoiPartOperation) polygonOperation.getSelectedItem();
        pendingPoints.clear(); rectangleStart = null; firstMidlinePoint = null; selectedVertex = null;
        var saved = traceDrafts.get(traceKey(traceDraft()));
        if (saved != null) { pendingPoints.addAll(saved.points()); rectangleStart = saved.rectangleStart(); firstMidlinePoint = saved.midlineStart(); }
        updateHint(); refreshGeometryContext(); updateTraceActionState(); canvas.repaint();
    }
    private void invalidateMeasurement() {
        anatomyReviewed.setSelected(false);
        if (hasSectionResults) {
            sectionResultState.setText("Historical area result · section geometry or identity changed. Recalculate before using it.");
        }
        status.setText("Geometry or metadata changed · review and recalculate. Saved serial records are unchanged.");
    }

    private void initializeRois() {
        final DefaultComboBoxModel<AnalysisRoi> model =
                new DefaultComboBoxModel<>();
        for (AnalysisRoi roi : base.regions()) {
            model.addElement(roi);
        }
        roiChoice.setModel(model);
        roiChoice.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index,
                    boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index,
                        selected, focus);
                if (value instanceof AnalysisRoi roi) {
                    setText(roi.name() + " · " + roi.side());
                }
                return this;
            }
        });
    }

    private void initializePreview() {
        final long token = ++generation;
        final AtomicBoolean stop = new AtomicBoolean(); cancellation = stop;
        setBusy(true); status.setText("Loading section preview…");
        worker = new SwingWorker<BufferedImage, Void>() {
            protected BufferedImage doInBackground() {
                verifySourcePixels();
                return org.atlasalign.plugin.analysis.AnalysisPreview.read(source, base, stop::get);
            }
            protected void done() {
                if (closed || generation != token) return;
                worker = null; setBusy(false);
                try { preview = get(); canvas.setImage(preview); status.setText("Preview ready. Traces stay in exact source coordinates."); }
                catch (Exception error) { status.setText("Source preview unavailable: " + rootMessage(error)); }
            }
        }; worker.execute();
    }

    private void buildUi() {
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        setPreferredSize(new Dimension(1140, 760));
        final JPanel header = new JPanel(new BorderLayout(4, 4));
        final JLabel title = new JLabel("CCI tissue geometry · section and serial measurements");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        header.add(title, BorderLayout.NORTH);
        final JPanel descriptors = new JPanel(new java.awt.GridLayout(0, 1, 0, 2));
        descriptors.add(sourceLabel);
        descriptors.add(calibrationLabel);
        descriptors.add(saveReadinessLabel);
        header.add(descriptors, BorderLayout.CENTER);
        header.add(planeReviewPanel(), BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);

        final JPanel metadata = metadataPanel();
        final JPanel tracing = tracingPanel();
        final JPanel settings = new JPanel(new BorderLayout(6, 6));
        settings.add(metadata, BorderLayout.NORTH);
        settings.add(tracing, BorderLayout.CENTER);
        final JScrollPane settingsScroll = new JScrollPane(settings);
        settingsScroll.setMinimumSize(new Dimension(280, 180));
        settingsScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        canvas.setMinimumSize(new Dimension(240, 240));
        final JSplitPane tracingSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                settingsScroll, canvas);
        tracingSplit.setResizeWeight(.28);
        final JTabbedPane tabs = new JTabbedPane();
        tabs.setName("cciTabs");
        final JPanel sectionTab = new JPanel(new BorderLayout(6, 6));
        sectionTab.add(tracingActionBar(), BorderLayout.NORTH);
        sectionTab.add(tracingSplit, BorderLayout.CENTER);
        var resultScroll = new JScrollPane(resultTable);
        resultScroll.setPreferredSize(new Dimension(600, 86));
        resultScroll.setColumnHeaderView(resultTable.getTableHeader());
        resultTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        configureTable(resultTable, 105, 120, 65, 110, 135, 135, 150, 160, 90, 135, 300);
        sectionResultPanel.setName("cciSectionResultPanel");
        sectionResultPanel.add(sectionResultState, BorderLayout.NORTH);
        sectionResultPanel.add(resultScroll, BorderLayout.CENTER);
        sectionResultPanel.setVisible(false);
        sectionTab.add(sectionResultPanel, BorderLayout.SOUTH);
        tracingSplit.setDividerLocation(315);
        tabs.addTab("Current section", sectionTab);
        tabs.addTab("Serial sections", serialPanel());
        add(tabs, BorderLayout.CENTER);

        final JPanel footer = new JPanel(new BorderLayout(6, 4));
        var feedback = new JPanel(new BorderLayout(3, 3));
        progress.setStringPainted(true); progress.setName("cciProgress"); progress.setString("Ready");
        feedback.add(progress, BorderLayout.NORTH); feedback.add(status, BorderLayout.SOUTH);
        footer.add(feedback, BorderLayout.CENTER);
        footer.add(actionBar(), BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);

        drawRole.setSelectedItem(DrawRole.NONE);
        updateTraceActionState();
        updateSeriesActionState();
        refreshGeometryContext();
    }

    private JPanel planeReviewPanel() {
        final JPanel panel = new JPanel(new BorderLayout(4, 3));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(205, 157, 79)),
                BorderFactory.createEmptyBorder(3, 5, 3, 5)));
        planeCaution.setName("cciPlaneCaution");
        planeCaution.setOpaque(true);
        planeCaution.setBackground(new Color(255, 246, 222));
        planeCaution.setForeground(new Color(125, 63, 0));
        planeCaution.setBorder(BorderFactory.createEmptyBorder(4, 5, 4, 5));
        planeDescription.setName("cciPlaneDescription");
        final JPanel compact = new JPanel(new BorderLayout(6, 0));
        compact.add(planeCaution, BorderLayout.CENTER);
        planeDetailsToggle.addActionListener(event -> {
            final boolean expanded = !planeDetails.isVisible();
            planeDetails.setVisible(expanded);
            planeDetailsToggle.setText(expanded ? "Hide plane details" : "Plane review details…");
            panel.revalidate();
            panel.repaint();
        });
        compact.add(planeDetailsToggle, BorderLayout.EAST);
        panel.add(compact, BorderLayout.NORTH);
        final JButton check = button("Check cutting plane…", "cciCheckCuttingPlane");
        check.setEnabled(checkCuttingPlane != null);
        check.setToolTipText(checkCuttingPlane == null ? "Open this workspace from an alignment review to adjust the atlas plane" : "Compare intact atlas landmarks, then return here to record your assessment");
        check.addActionListener(event -> { if (checkCuttingPlane != null) checkCuttingPlane.run(); });
        planeAssessment.setName("cciPlaneAssessment"); planeNotes.setName("cciPlaneNotes");
        planeNotes.setToolTipText("Optional notes about the landmarks and uncertainty");
        final JButton record = button("Record assessment", "cciRecordPlaneAssessment");
        record.addActionListener(event -> recordPlaneAssessment());
        final JPanel actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 0));
        actions.add(check); actions.add(planeAssessment); actions.add(record);
        final JPanel notes = new JPanel(new BorderLayout(6, 0));
        notes.add(new JLabel("Notes"), BorderLayout.WEST); notes.add(planeNotes);
        final JPanel controls = new JPanel(new BorderLayout(3, 3));
        controls.add(planeDescription, BorderLayout.NORTH);
        controls.add(actions, BorderLayout.CENTER);
        controls.add(notes, BorderLayout.SOUTH);
        planeWarning.setName("cciPlaneWarning"); planeWarning.setEditable(false);
        planeWarning.setLineWrap(true); planeWarning.setWrapStyleWord(true); planeWarning.setOpaque(false);
        planeDetails.setName("cciPlaneDetails");
        planeDetails.add(controls, BorderLayout.NORTH);
        planeDetails.add(planeWarning, BorderLayout.SOUTH);
        planeDetails.setVisible(false);
        panel.add(planeDetails, BorderLayout.CENTER);
        return panel;
    }

    private org.atlasalign.plugin.analysis.AlignmentPlaneContext latestPlane() {
        try {
            var value = planeCapture.get();
            return value != null && value.sourcePixelSha256().equals(base.source().pixelSha256()) ? value : null;
        } catch (RuntimeException unavailable) { return null; }
    }

    private void recordPlaneAssessment() {
        try {
            ensureCurrentSource();
            var selected = (CciPlaneReview.Assessment) planeAssessment.getSelectedItem();
            var plane = latestPlane();
            if (selected != CciPlaneReview.Assessment.NOT_CHECKED && (plane == null
                    || plane.registrationSlice() != base.selection().firstSlice()
                    || plane.registrationFrame() != base.selection().frame()))
                throw new IllegalArgumentException("Check the alignment on the same optical Z and time point as this CCI section before recording an assessment.");
            planeReview = selected == CciPlaneReview.Assessment.NOT_CHECKED ? CciPlaneReview.unchecked()
                    : new CciPlaneReview(plane, selected, java.time.Instant.now().toString(), planeNotes.getText());
            invalidateMeasurement(); refreshPlaneReview();
            status.setText("Plane assessment recorded. Review the tissue boundary before measuring.");
        } catch (RuntimeException error) { status.setText(error.getMessage()); }
    }

    /** Called on return from alignment, on alignment publication, and before a new measurement. */
    public void refreshPlaneReview() {
        var current = latestPlane();
        planeDescription.setText(current == null ? "Atlas plane unavailable — open alignment to check it" : current.description());
        boolean inputCurrent = sourceStillCurrent();
        String warning = inputCurrent ? planeReview.warning(current, base.selection().firstSlice(), base.selection().frame())
                : inputScopeWarning();
        if (!warning.equals(lastPlaneWarning) && !lastPlaneWarning.isBlank()) anatomyReviewed.setSelected(false);
        lastPlaneWarning = warning; planeWarning.setText(warning);
        boolean suitable = inputCurrent && planeReview.assessment() == CciPlaneReview.Assessment.SUITABLE
                && planeReview.current(current, base.selection().firstSlice(), base.selection().frame());
        planeWarning.setForeground(suitable ? new Color(28, 90, 68) : new Color(150, 70, 0));
        final boolean planeCurrent = planeReview.current(current,
                base.selection().firstSlice(), base.selection().frame());
        final String conciseState;
        if (!inputCurrent) {
            conciseState = "Input changed; plane review and measurement are blocked.";
        } else if (!planeCurrent || planeReview.assessment()
                == CciPlaneReview.Assessment.NOT_CHECKED) {
            conciseState = "Plane unchecked or stale; compare intact landmarks at matching Z/time.";
        } else if (planeReview.assessment() == CciPlaneReview.Assessment.UNCERTAIN) {
            conciseState = "Plane comparison is uncertain; estimates may span different anatomy.";
        } else {
            conciseState = "Reviewer marked plane suitable; confirm landmarks before interpreting.";
        }
        planeCaution.setText("<html><b>CAUTION</b> · " + conciseState
                + "<br/>CCI geometry does not establish anatomical equivalence.</html>");
        planeCaution.setToolTipText(warning);
    }

    private JPanel metadataPanel() {
        final JPanel panel = new JPanel(new java.awt.GridLayout(0, 2, 6, 4));
        panel.setBorder(BorderFactory.createTitledBorder(
                "Section identity and independent measurements"));
        panel.add(new JLabel("Animal ID")); panel.add(animalId);
        panel.add(new JLabel("Section ID")); panel.add(sectionId);
        panel.add(new JLabel("Sample order")); panel.add(order);
        panel.add(new JLabel("Injured side")); panel.add(injuredSide);
        panel.add(new JLabel("Compartment")); panel.add(compartment);
        panel.add(new JLabel("Distance along series (µm)")); panel.add(sectionPosition);
        sectionPosition.setToolTipText("Distance from your chosen series origin, increasing with section order; leave blank if unknown. This is not optical Z or a signed bregma coordinate.");
        panel.add(new JLabel("Optical Z step (µm)")); panel.add(opticalZStep);
        panel.add(new JLabel("Cut thickness (µm)")); panel.add(cutThickness);
        panel.add(anatomyReviewed); panel.add(anatomyStatus);
        panel.add(new JLabel("Entry state")); panel.add(entryState);
        return panel;
    }

    private JPanel tracingPanel() {
        final JPanel panel = new JPanel(new BorderLayout(6, 6));
        panel.setPreferredSize(new Dimension(300, 350));
        final JPanel top = new JPanel(new java.awt.GridLayout(0, 1, 4, 4));
        top.setBorder(BorderFactory.createTitledBorder(
                "Editable source-space geometry"));
        top.add(new JLabel("Manual vertices stay exact; automated traces are preview-only proposals."));
        final JPanel suggestion = new JPanel(new java.awt.GridLayout(0, 1, 4, 3));
        suggestion.setBorder(BorderFactory.createTitledBorder(
                "Suggest visible tissue"));
        suggestion.add(new JLabel("Foreground proposals do not label lesions, cavities, or tears."));
        suggestion.add(row(new JLabel("Image coverage"), traceCoverage));
        suggestion.add(row(new JLabel("Injured side on image"), injuredImageSide));
        suggestion.add(row(suggestInjuryTracesAction,
                applyTraceSuggestionAction,
                replaceTraceSuggestionAction,
                cancelTraceSuggestionAction));
        suggestion.add(traceSuggestionStatus);
        suggestInjuryTracesAction.addActionListener(event ->
                suggestInjuryTraces());
        applyTraceSuggestionAction.addActionListener(event ->
                applyTraceSuggestion(false));
        replaceTraceSuggestionAction.addActionListener(event ->
                applyTraceSuggestion(true));
        cancelTraceSuggestionAction.addActionListener(event ->
                cancelTraceSuggestion());
        top.add(suggestion);
        top.add(roiChoice);
        final JButton useReference = button("Use ROI as reference",
                "cciUseRoiReference");
        final JButton useObserved = button("Use ROI as remaining tissue",
                "cciUseRoiObserved");
        useObserved.setToolTipText("Use the selected ROI for the tissue still present on the injured side, not the missing cavity.");
        useReference.addActionListener(event -> useSelectedRoi(true));
        useObserved.addActionListener(event -> useSelectedRoi(false));
        top.add(useReference); top.add(useObserved);
        top.add(drawMode);
        top.add(polygonOperation);
        top.add(buttonAction("Show me · CCI tracing", "cciHelp", () -> org.atlasalign.plugin.review.WorkflowHelp.show(this, "cci")));
        geometryContextLabel.setBorder(BorderFactory.createEmptyBorder(3, 2, 3, 2));
        panel.add(top, BorderLayout.NORTH);
        panel.add(geometryContextLabel, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel tracingActionBar() {
        final JPanel panel = new JPanel(new BorderLayout(4, 3));
        panel.setBorder(BorderFactory.createTitledBorder("Tracing actions · fixed beside the canvas"));
        drawRole.setPreferredSize(new Dimension(265, drawRole.getPreferredSize().height));
        final JPanel roleActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 1));
        roleActions.add(new JLabel("Active role"));
        roleActions.add(drawRole);
        roleActions.add(finishPolygonAction);
        roleActions.add(cancelDrawingAction);
        final JPanel historyActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 1));
        historyActions.add(undoAction);
        historyActions.add(redoAction);
        historyActions.add(generateMirrorAction);
        historyActions.add(applyMirrorRebuildAction);
        historyActions.add(cancelMirrorRebuildAction);
        panel.add(roleActions, BorderLayout.NORTH);
        panel.add(historyActions, BorderLayout.CENTER);
        panel.add(toolHint, BorderLayout.SOUTH);
        finishPolygonAction.addActionListener(event -> finishPolygon());
        cancelDrawingAction.addActionListener(event -> cancelDrawing());
        undoAction.addActionListener(event -> undoEdit());
        redoAction.addActionListener(event -> redoEdit());
        generateMirrorAction.addActionListener(event -> generateMirror());
        applyMirrorRebuildAction.addActionListener(event -> applyPendingMirrorRebuild());
        cancelMirrorRebuildAction.addActionListener(event -> cancelPendingMirrorRebuild());
        return panel;
    }

    private JPanel serialPanel() {
        // Keep enough height for section rows and the summary at compact window sizes,
        // including platforms with taller table headers and scrollbars.
        final JPanel panel = new JPanel(new BorderLayout(7, 2));
        final JPanel plan = new JPanel(new BorderLayout());
        plan.setBorder(BorderFactory.createTitledBorder(
                "Sampling plan · distance between sections · gaps stay missing"));
        final JPanel planFields = new JPanel(new java.awt.GridBagLayout());
        final JPanel methodField = new JPanel(new BorderLayout(5, 0));
        methodField.add(new JLabel("Method"), BorderLayout.WEST);
        samplingMethod.setPreferredSize(new Dimension(220, samplingMethod.getPreferredSize().height));
        samplingMethod.setMinimumSize(new Dimension(140, samplingMethod.getMinimumSize().height));
        methodField.add(samplingMethod, BorderLayout.CENTER);
        final JPanel intervalField = new JPanel(new BorderLayout(5, 0));
        intervalField.add(new JLabel("Sample interval (µm)"), BorderLayout.WEST);
        interval.setMinimumSize(new Dimension(60, interval.getMinimumSize().height));
        intervalField.add(interval, BorderLayout.CENTER);
        final var planConstraints = new java.awt.GridBagConstraints();
        planConstraints.gridx = 0;
        planConstraints.gridy = 0;
        planConstraints.weightx = 1;
        planConstraints.fill = java.awt.GridBagConstraints.HORIZONTAL;
        planFields.add(methodField, planConstraints);
        planConstraints.gridx = 1;
        planConstraints.weightx = .4;
        planConstraints.insets = new java.awt.Insets(0, 8, 0, 0);
        planFields.add(intervalField, planConstraints);
        planConstraints.gridx = 2;
        planConstraints.weightx = 0;
        planConstraints.fill = java.awt.GridBagConstraints.NONE;
        completeCoverage.setToolTipText("Confirm that the series covers the intended range. Gaps stay missing; they are not interpolated.");
        planFields.add(completeCoverage, planConstraints);
        plan.add(planFields, BorderLayout.CENTER);
        panel.add(plan, BorderLayout.NORTH);
        sectionTable.setFillsViewportHeight(true);
        var sectionScroll = serialTableScroll(sectionTable, 2); sectionScroll.setColumnHeaderView(sectionTable.getTableHeader());
        configureTable(sectionTable, 165, 75, 165, 130, 80, 170);
        sectionTable.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateSeriesActionState();
        });
        final var recordsConstraints = new java.awt.GridBagConstraints();
        recordsConstraints.gridx = 0;
        recordsConstraints.gridy = 0;
        recordsConstraints.weightx = 1;
        recordsConstraints.weighty = 0.6;
        recordsConstraints.fill = java.awt.GridBagConstraints.BOTH;
        serialTables.add(sectionScroll, recordsConstraints);
        final JPanel tables = new JPanel(new BorderLayout(3, 1));
        tables.add(seriesResultState, BorderLayout.NORTH);
        tables.add(serialTables, BorderLayout.CENTER);
        panel.add(tables, BorderLayout.CENTER);
        final JButton addCurrent = button("Add current section",
                "cciAddSection");
        final JButton importSections = button("Load saved sections…",
                "cciImportSections");
        final JButton measureSeries = button("Calculate summary",
                "cciMeasureSeries");
        addCurrent.setToolTipText("Add the current measured, missing, or failed section to this series.");
        replaceSectionAction.setToolTipText("Replace the selected record using the current section fields; Undo series restores it.");
        addCurrent.addActionListener(event -> addCurrentSection());
        replaceSectionAction.addActionListener(event -> replaceSelectedSection());
        importSections.addActionListener(event -> chooseImport());
        measureSeries.addActionListener(event -> startSeriesMeasurement());
        undoSeriesAction.addActionListener(event -> undoSeriesEdit());
        redoSeriesAction.addActionListener(event -> redoSeriesEdit());
        var remove = buttonAction("Remove selected", "cciRemoveSection",
                this::removeSelectedSection);
        var serialActions = new JPanel(new java.awt.GridLayout(0, 4, 5, 2));
        for (var action : List.of(addCurrent, replaceSectionAction, importSections,
                remove, undoSeriesAction, redoSeriesAction, measureSeries)) serialActions.add(action);
        panel.add(serialActions, BorderLayout.SOUTH);
        serialSummaryScroll.setPreferredSize(new Dimension(600, 110));
        serialSummaryScroll.setColumnHeaderView(seriesTable.getTableHeader());
        configureTable(seriesTable, 105, 105, 115, 190, 125, 120, 75, 75,
                75, 85, 220, 140, 140, 150, 160, 125, 125, 150, 160, 195,
                190, 195, 205, 340);
        seriesModel.addTableModelListener(event -> {
            final boolean showSummary = seriesModel.getRowCount() > 0;
            if (showSummary == (serialSummaryScroll.getParent() != null)) return;
            if (showSummary) {
                final var summaryConstraints = new java.awt.GridBagConstraints();
                summaryConstraints.gridx = 0;
                summaryConstraints.gridy = 1;
                summaryConstraints.weightx = 1;
                summaryConstraints.weighty = 0.4;
                summaryConstraints.fill = java.awt.GridBagConstraints.BOTH;
                summaryConstraints.insets = new java.awt.Insets(4, 0, 0, 0);
                serialTables.add(serialSummaryScroll, summaryConstraints);
            } else {
                serialTables.remove(serialSummaryScroll);
            }
            serialTables.revalidate();
            serialTables.repaint();
        });
        return panel;
    }

    private static JScrollPane serialTableScroll(JTable table, int minimumRows) {
        return new JScrollPane(table) {
            @Override public Dimension getMinimumSize() {
                final Dimension inherited = super.getMinimumSize();
                final var insets = getInsets();
                final var border = getViewportBorder();
                final var viewportInsets = border == null ? new java.awt.Insets(0, 0, 0, 0)
                        : border.getBorderInsets(this);
                final int header = getColumnHeader() == null ? 0 : getColumnHeader().getPreferredSize().height;
                final int scrollbar = getHorizontalScrollBarPolicy() == HORIZONTAL_SCROLLBAR_NEVER
                        ? 0 : getHorizontalScrollBar().getPreferredSize().height;
                final int requiredHeight = insets.top + insets.bottom + viewportInsets.top + viewportInsets.bottom
                        + header + scrollbar + table.getRowHeight() * minimumRows;
                return new Dimension(Math.max(100, inherited.width), Math.max(requiredHeight, inherited.height));
            }
        };
    }

    private static String readableValue(Object value) {
        if (value == AnatomyStatus.VISIBLE_BOUNDARY) return "Boundary visible";
        if (value == AnatomyStatus.UNCERTAIN_BOUNDARY) return "Boundary uncertain";
        if (value == AnatomyStatus.NOT_ASSESSED) return "Not reviewed";
        if (value == SectionState.MEASURED) return "Available to measure";
        if (value == SectionState.MISSING) return "Missing section";
        if (value == SectionState.FAILED) return "Unusable section";
        if (value == RoiPartOperation.ADD) return "Include area";
        if (value == RoiPartOperation.SUBTRACT) return "Exclude area";
        if (value instanceof Enum<?> e) {
            String text = e.name().replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
            return Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
        if (value instanceof Double n) return String.format(java.util.Locale.ROOT, "%.6g", n);
        return value == null ? "" : value.toString();
    }

    private static void configureTable(JTable table, int... widths) {
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        table.setDefaultRenderer(Object.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override protected void setValue(Object value) { setText(readableValue(value)); setToolTipText(value == null ? null : value.toString()); }
        });
    }

    private JPanel actionBar() {
        final JButton measure = button("Measure current geometry",
                "cciMeasureCurrent");
        final JButton save = button("Save workspace…", "cciSave");
        final JButton open = button("Open workspace…", "cciOpen");
        final JButton exportSections = button("Export current CSV…",
                "cciExportSections");
        final JButton exportSeries = button("Export series CSV…",
                "cciExportSeries");
        measure.addActionListener(event -> startCurrentMeasurement());
        save.addActionListener(event -> chooseSave());
        open.addActionListener(event -> chooseOpen());
        exportSections.addActionListener(event -> chooseSectionExport());
        exportSeries.addActionListener(event -> chooseSeriesExport());
        var actions = new JPanel(new java.awt.GridLayout(2, 3, 5, 4));
        for (var b : List.of(measure, save, open, exportSections, exportSeries)) actions.add(b);
        return actions;
    }

    private void activateRole(DrawRole role) {
        drawRole.setSelectedItem(role);
    }
    private void updateHint() {
        final String instruction = switch (activeRole) {
            case NONE -> "Choose a drawing action to begin.";
            case REFERENCE -> "Draw the contralateral reference; click Finish polygon when complete.";
            case OBSERVED -> "Trace observed injured tissue only; preserve holes with SUBTRACT polygons.";
            case ARTIFACT -> "Mark tears, folds, or unreadable artifacts separately from cavity/lesion.";
            case CAVITY -> "Optional: trace a visible cavity as its own geometry.";
            case MIDLINE -> "Click two distinct points along the anatomical midline.";
            case EDIT_MIRROR -> "Drag a mirror vertex to refine its exact source-space coordinate.";
        };
        toolHint.setText(activeRole == DrawRole.NONE ? instruction
                : activeRole.toString() + " · " + instruction);
    }

    private void useSelectedRoi(boolean asReference) {
        final AnalysisRoi roi = (AnalysisRoi) roiChoice.getSelectedItem();
        if (roi == null) {
            status.setText("No existing ROI is available; draw the outline directly.");
            return;
        }
        pushUndo();
        final Shape selected = fromAnalysisRoi(roi,
                base.selection().firstSlice());
        if (asReference) {
            updateActive(new GeometryDraft(selected,
                    activeGeometry().referenceMirror(),
                    activeGeometry().observed(),
                    activeGeometry().artifactExclusions(),
                    activeGeometry().currentMidline(),
                    activeGeometry().artifactMirror(),
                    activeGeometry().cavity()));
            status.setText("Reference source copied from the selected ROI. Generate its mirror after reviewing the midline.");
        } else {
            updateActive(new GeometryDraft(activeGeometry().originalReference(),
                    activeGeometry().referenceMirror(), selected,
                    activeGeometry().artifactExclusions(),
                    activeGeometry().currentMidline(),
                    activeGeometry().artifactMirror(),
                    activeGeometry().cavity()));
            status.setText("Observed geometry copied from the selected ROI; it remains independent of the alignment ROI.");
        }
        canvas.repaint();
    }

    private static Shape fromAnalysisRoi(AnalysisRoi roi, int slice) {
        final List<AnalysisRoi.Part> parts = roi.perSliceOutlines()
                .getOrDefault(slice, roi.outline());
        final List<Polygon> additions = new ArrayList<>();
        final List<Polygon> exclusions = new ArrayList<>();
        for (AnalysisRoi.Part part : parts) {
            final Polygon polygon = new Polygon(part.id(), part.vertices()
                    .stream().map(vertex -> new Point(vertex.x(), vertex.y()))
                    .toList());
            (part.operation() == RoiPartOperation.ADD ? additions
                    : exclusions).add(polygon);
        }
        for (AnalysisRoi.Part part : roi.exclusions()) {
            exclusions.add(new Polygon("captured-exclusion:" + part.id(),
                    part.vertices().stream()
                            .map(vertex -> new Point(vertex.x(), vertex.y()))
                            .toList()));
        }
        if (additions.isEmpty()) {
            throw new IllegalArgumentException(
                    "The selected ROI has no ADD geometry on this source plane");
        }
        return new Shape(additions, exclusions);
    }

    private void generateMirror() {
        final GeometryDraft draft = activeGeometry();
        final Midline midline = effectiveMidline(draft);
        if (draft.originalReference() == null || midline == null) {
            status.setText("Choose a reference outline and mark the two-point midline first.");
            return;
        }
        try {
            final CalibrationMetadata calibration = base.source().metadata()
                    .calibration();
            final boolean referenceCurrent = referenceMirrorCurrent(draft);
            final MirroredShape reference = referenceCurrent
                    ? draft.referenceMirror()
                    : CciGeometry.mirror(draft.originalReference(), midline,
                            calibration);
            final Shape artifacts = draft.artifactExclusions() == null
                    ? Shape.empty() : draft.artifactExclusions();
            final MirroredShape artifactMirror = CciGeometry.mirror(artifacts,
                    midline, calibration);
            if (referenceCurrent) {
                final Shape existingArtifacts = draft.artifactExclusions() == null
                        ? Shape.empty() : draft.artifactExclusions();
                if (existingArtifacts.equals(artifacts)
                        && Objects.equals(draft.artifactMirror(), artifactMirror)) {
                    status.setText("Reference mirror is unchanged; artifact reflection is already current.");
                } else {
                    pushUndo();
                    updateActive(new GeometryDraft(draft.originalReference(),
                            draft.referenceMirror(), draft.observed(), artifacts,
                            draft.currentMidline(), artifactMirror, draft.cavity()));
                    status.setText("Artifact reflection refreshed. The exact generated and reviewed reference mirror was preserved.");
                }
            } else {
                pendingMirrorRebuild = new PendingMirrorRebuild(activeCompartment(),
                        draft.originalReference(), midline, reference,
                        artifacts, artifactMirror);
                status.setText("Reference or midline changed. Preview is shown; Apply replaces the old mirror, Cancel keeps installed geometry.");
                refreshGeometryContext();
                updateTraceActionState();
            }
            canvas.repaint();
        } catch (RuntimeException error) {
            status.setText("Mirror could not be generated: " + error.getMessage());
        }
    }

    private static boolean referenceMirrorCurrent(GeometryDraft draft) {
        return draft.referenceMirror() != null
                && draft.originalReference() != null
                && draft.originalReference().equals(
                        draft.referenceMirror().sourceGeometry())
                && (draft.currentMidline() == null
                        || draft.currentMidline().equals(
                                draft.referenceMirror().midline()));
    }

    private static Midline effectiveMidline(GeometryDraft draft) {
        if (draft.currentMidline() != null) return draft.currentMidline();
        if (draft.referenceMirror() != null) return draft.referenceMirror().midline();
        return draft.artifactMirror() == null ? null : draft.artifactMirror().midline();
    }

    private void applyPendingMirrorRebuild() {
        final PendingMirrorRebuild pending = pendingMirrorRebuild;
        if (pending == null || pending.compartment() != activeCompartment()) {
            status.setText("Choose the compartment with the pending mirror preview first.");
            return;
        }
        final GeometryDraft draft = activeGeometry();
        if (!Objects.equals(draft.originalReference(), pending.sourceReference())
                || !Objects.equals(effectiveMidline(draft), pending.midline())) {
            pendingMirrorRebuild = null;
            status.setText("The source or midline changed after preview. Generate a new preview before applying.");
            refreshGeometryContext(); updateTraceActionState(); canvas.repaint();
            return;
        }
        pushUndo();
        updateActive(new GeometryDraft(draft.originalReference(),
                pending.referenceMirror(), draft.observed(), pending.artifacts(),
                pending.midline(), pending.artifactMirror(), draft.cavity()));
        status.setText("Reference and artifact mirrors rebuilt as one geometry edit. Undo restores every prior role.");
        canvas.repaint();
    }

    private void cancelPendingMirrorRebuild() {
        if (pendingMirrorRebuild == null) {
            status.setText("There is no pending mirror preview to cancel.");
            return;
        }
        pendingMirrorRebuild = null;
        status.setText("Mirror preview canceled; installed geometry is unchanged.");
        refreshGeometryContext(); updateTraceActionState(); canvas.repaint();
    }

    private void finishPolygon() {
        if (activeRole == DrawRole.MIDLINE
                || activeRole == DrawRole.EDIT_MIRROR
                || activeRole == DrawRole.NONE) {
            status.setText("There is no unfinished polygon to finish.");
            return;
        }
        if (pendingPoints.size() < 3) {
            status.setText("A polygon needs at least three source-space points.");
            return;
        }
        final ShapeOperation operation = activeOperation == RoiPartOperation.ADD
                ? ShapeOperation.ADD : ShapeOperation.SUBTRACT;
        if (activeRole == DrawRole.CAVITY
                && operation == ShapeOperation.SUBTRACT) {
            status.setText("Cavity geometry is an optional positive outline; use ADD for this trace.");
            return;
        }
        pushUndo();
        final Polygon polygon = new Polygon(UUID.randomUUID().toString(),
                List.copyOf(pendingPoints));
        applyPolygon(activeRole, polygon, operation);
        pendingPoints.clear();
        canvas.repaint();
        status.setText("Polygon added with exact vertices. Use Undo to reverse this complete edit.");
        updateTraceActionState();
    }

    private enum ShapeOperation { ADD, SUBTRACT }

    private void addPoint(Point point) {
        if (activeRole == DrawRole.MIDLINE) {
            if (firstMidlinePoint == null) {
                firstMidlinePoint = point;
                status.setText("Midline start recorded. Click its second point.");
            } else {
                if (firstMidlinePoint.equals(point)) {
                    status.setText("Midline endpoints must be distinct.");
                    return;
                }
                try {
                    pushUndo();
                    final GeometryDraft old = activeGeometry();
                    updateActive(new GeometryDraft(old.originalReference(),
                            old.referenceMirror(), old.observed(),
                            old.artifactExclusions(),
                            new Midline(firstMidlinePoint, point),
                            old.artifactMirror(), old.cavity()));
                    firstMidlinePoint = null;
                    status.setText("Two-point midline stored. Generate the mirror when ready; prior geometry is retained until then.");
                    activateRole(DrawRole.NONE);
                } catch (IllegalArgumentException error) {
                    status.setText(error.getMessage());
                }
            }
            updateTraceActionState(); canvas.repaint();
            return;
        }
        if (activeRole == DrawRole.EDIT_MIRROR || activeRole == DrawRole.NONE) {
            return;
        }
        if (activeDrawMode == DrawMode.RECTANGLE) {
            if (rectangleStart == null) {
                rectangleStart = point;
                status.setText("Rectangle first corner recorded. Click the opposite corner.");
            } else {
                final Polygon polygon = rectangle(
                        UUID.randomUUID().toString(), rectangleStart, point);
                if (activeRole == DrawRole.CAVITY
                        && activeOperation == RoiPartOperation.SUBTRACT) {
                    status.setText("Cavity geometry must be an ADD outline.");
                    return;
                }
                pushUndo();
                applyPolygon(activeRole, polygon,
                        activeOperation == RoiPartOperation.ADD
                                ? ShapeOperation.ADD : ShapeOperation.SUBTRACT);
                rectangleStart = null;
                status.setText("Rectangle added as four exact source-space vertices.");
            }
        } else {
            pendingPoints.add(point);
            status.setText("Vertex " + pendingPoints.size()
                    + " recorded; finish the polygon when complete.");
        }
        updateTraceActionState(); canvas.repaint();
    }

    private void applyPolygon(DrawRole role, Polygon polygon,
            ShapeOperation operation) {
        final GeometryDraft old = activeGeometry();
        GeometryDraft updated = old;
        switch (role) {
            case REFERENCE -> updated = new GeometryDraft(
                    append(old.originalReference(), polygon, operation),
                    old.referenceMirror(), old.observed(),
                    old.artifactExclusions(), old.currentMidline(),
                    old.artifactMirror(), old.cavity());
            case OBSERVED -> updated = new GeometryDraft(
                    old.originalReference(), old.referenceMirror(),
                    append(old.observed(), polygon, operation),
                    old.artifactExclusions(), old.currentMidline(),
                    old.artifactMirror(), old.cavity());
            case ARTIFACT -> updated = new GeometryDraft(
                    old.originalReference(), old.referenceMirror(),
                    old.observed(), append(old.artifactExclusions(), polygon,
                            operation), old.currentMidline(),
                    old.artifactMirror(), old.cavity());
            case CAVITY -> updated = new GeometryDraft(
                    old.originalReference(), old.referenceMirror(),
                    old.observed(), old.artifactExclusions(),
                    old.currentMidline(), old.artifactMirror(),
                    append(old.cavity(), polygon, ShapeOperation.ADD));
            case NONE, MIDLINE, EDIT_MIRROR -> { }
        }
        updateActive(updated);
    }

    private static Shape append(Shape source, Polygon polygon,
            ShapeOperation operation) {
        final List<Polygon> additions = new ArrayList<>();
        final List<Polygon> exclusions = new ArrayList<>();
        if (source != null) {
            additions.addAll(source.additions());
            exclusions.addAll(source.exclusions());
        }
        (operation == ShapeOperation.ADD ? additions : exclusions).add(polygon);
        return new Shape(additions, exclusions);
    }

    private void undoEdit() {
        if (undo.isEmpty()) {
            status.setText("No completed geometry edit to undo.");
            return;
        }
        pendingMirrorRebuild = null;
        redo.push(new EnumMap<>(geometry));
        geometry.clear(); geometry.putAll(undo.pop()); invalidateMeasurement();
        refreshGeometryContext(); updateTraceActionState();
        canvas.repaint();
        status.setText("Undid one complete geometry edit.");
    }

    private void redoEdit() {
        if (redo.isEmpty()) return;
        pendingMirrorRebuild = null;
        undo.push(new EnumMap<>(geometry)); geometry.clear(); geometry.putAll(redo.pop());
        invalidateMeasurement(); refreshGeometryContext(); updateTraceActionState(); canvas.repaint(); status.setText("Redid one complete geometry edit.");
    }

    private void pushUndo() {
        pendingMirrorRebuild = null;
        redo.clear();
        undo.push(new EnumMap<>(geometry));
        while (undo.size() > 100) {
            undo.removeLast();
        }
        updateTraceActionState();
    }

    private void cancelDrawing() {
        pendingPoints.clear();
        rectangleStart = null;
        firstMidlinePoint = null;
        selectedVertex = null;
        activateRole(DrawRole.NONE);
        status.setText("Unfinished drawing cleared; completed geometry is unchanged.");
        updateTraceActionState();
    }

    private void startVertexDrag(Point sourcePoint) {
        final MirroredShape mirror = activeGeometry().referenceMirror();
        if (mirror == null) {
            status.setText("Generate a mirror before editing it.");
            return;
        }
        final VertexAddress address = nearestVertex(mirror.reviewedGeometry(),
                sourcePoint, 8.0 / canvas.scale());
        if (address == null) {
            status.setText("Click within eight display pixels of a mirror vertex to edit it.");
            return;
        }
        selectedVertex = address;
    }

    private void moveSelectedVertex(Point point) {
        if (selectedVertex == null) {
            return;
        }
        final GeometryDraft old = activeGeometry();
        final MirroredShape mirror = old.referenceMirror();
        final Shape edited = replaceVertex(mirror.reviewedGeometry(),
                selectedVertex, point);
        updateActive(new GeometryDraft(old.originalReference(),
                mirror.withReviewedGeometry(edited), old.observed(),
                old.artifactExclusions(), old.currentMidline(),
                old.artifactMirror(), old.cavity()));
        canvas.repaint();
    }

    private static VertexAddress nearestVertex(Shape shape, Point point,
            double tolerance) {
        double best = tolerance * tolerance;
        VertexAddress nearest = null;
        for (int polygon = 0; polygon < shape.additions().size(); polygon++) {
            final List<Point> vertices = shape.additions().get(polygon).vertices();
            for (int vertex = 0; vertex < vertices.size(); vertex++) {
                final double distance = distanceSquared(point,
                        vertices.get(vertex));
                if (distance <= best) {
                    best = distance;
                    nearest = new VertexAddress(false, polygon, vertex);
                }
            }
        }
        for (int polygon = 0; polygon < shape.exclusions().size(); polygon++) {
            final List<Point> vertices = shape.exclusions().get(polygon).vertices();
            for (int vertex = 0; vertex < vertices.size(); vertex++) {
                final double distance = distanceSquared(point,
                        vertices.get(vertex));
                if (distance <= best) {
                    best = distance;
                    nearest = new VertexAddress(true, polygon, vertex);
                }
            }
        }
        return nearest;
    }

    private static double distanceSquared(Point left, Point right) {
        final double dx = left.x() - right.x();
        final double dy = left.y() - right.y();
        return dx * dx + dy * dy;
    }

    private static Shape replaceVertex(Shape shape, VertexAddress address,
            Point updated) {
        final List<Polygon> additions = new ArrayList<>(shape.additions());
        final List<Polygon> exclusions = new ArrayList<>(shape.exclusions());
        final List<Polygon> target = address.exclusion()
                ? exclusions : additions;
        final Polygon old = target.get(address.polygonIndex());
        final List<Point> points = new ArrayList<>(old.vertices());
        points.set(address.vertexIndex(), updated);
        target.set(address.polygonIndex(), new Polygon(old.id(), points));
        return new Shape(additions, exclusions);
    }

    private void updateActive(GeometryDraft updated) {
        geometry.put(activeCompartment(), updated);
        if (pendingMirrorRebuild != null
                && pendingMirrorRebuild.compartment() == activeCompartment()) {
            pendingMirrorRebuild = null;
        }
        if (pendingTraceSuggestion != null
                && pendingTraceSuggestion.compartment() == activeCompartment()) {
            pendingTraceSuggestion = null;
        }
        invalidateMeasurement(); refreshGeometryContext(); updateTraceActionState();
    }

    private GeometryDraft activeGeometry() {
        return geometry.get(activeCompartment());
    }

    private Compartment activeCompartment() {
        return (Compartment) compartment.getSelectedItem();
    }

    private Draft currentDraft() {
        final String animal = requireText(animalId.getText(), "Animal ID");
        final String section = requireText(sectionId.getText(), "Section ID");
        final int sampleOrder = (Integer) order.getValue();
        final Side side = (Side) injuredSide.getSelectedItem();
        final int width = base.source().metadata().width();
        final int height = base.source().metadata().height();
        final CalibrationMetadata calibration = base.source().metadata()
                .calibration();
        final Map<Compartment, GeometryData> stored = storedGeometry();
        return new Draft(animal, section, sampleOrder, side,
                optionalNumber(sectionPosition, "sampled section position", true),
                optionalNumber(opticalZStep, "optical Z step", false),
                optionalNumber(cutThickness, "cut-section thickness", false),
                width, height, calibration,
                base.source().pixelSha256(), sourcePlane(), anatomyReviewed.isSelected(),
                (AnatomyStatus) anatomyStatus.getSelectedItem(), stored, planeReview);
    }

    private CciWorkspaceStore.SourcePlane sourcePlane() {
        return new CciWorkspaceStore.SourcePlane(base.selection().channels().get(0).sourceChannel(),
                base.selection().firstSlice(), base.selection().frame(), base.sourceContext());
    }

    private CciSection currentSection() {
        refreshPlaneReview();
        if (!anatomyReviewed.isSelected()) throw new IllegalArgumentException("Review the tissue boundary and anatomy before measuring");
        if (anatomyStatus.getSelectedItem() == AnatomyStatus.NOT_ASSESSED)
            throw new IllegalArgumentException("Choose visible or uncertain boundary after reviewing this section");
        final Draft draft = currentDraft();
        final EnumMap<Compartment, CompartmentGeometry> completed =
                new EnumMap<>(Compartment.class);
        for (Map.Entry<Compartment, GeometryData> entry
                : draft.compartments().entrySet()) {
            final GeometryData value = entry.getValue();
            if (value.referenceMirror() == null
                    || value.observedInjuredFootprint() == null
                    || value.artifactExclusionMirror() == null) {
                continue;
            }
            try {
                completed.put(entry.getKey(), value.toDomain());
            } catch (IllegalArgumentException staleMirror) {
                if (entry.getKey() == activeCompartment()) {
                    final boolean referenceStale = value.originalReferenceGeometry() == null
                            || !value.originalReferenceGeometry().equals(
                                    value.referenceMirror().sourceGeometry())
                            || value.currentMidline() != null
                                    && !value.currentMidline().equals(
                                            value.referenceMirror().midline());
                    throw new IllegalArgumentException(referenceStale
                            ? "Reference source or midline changed. Generate a mirror preview and Apply the rebuild before measuring."
                            : "Artifact exclusions changed. Refresh their reflection before measuring.", staleMirror);
                }
            }
        }
        if (!completed.containsKey(activeCompartment())) {
            throw new IllegalArgumentException(
                    "Finish the selected compartment's reference, mirror, observed footprint, and artifact review first");
        }
        return new CciSection(draft.animalId(), draft.sectionId(), draft.order(),
                draft.injuredSide(), draft.sampledSectionPositionMicrons(),
                draft.opticalZStepMicrons(),
                draft.cutSectionThicknessMicrons(), draft.sourceWidth(),
                draft.sourceHeight(), draft.sourceCalibration(), completed);
    }

    public Document currentDocument() {
        final var editing = editingState();
        try {
            return new Document(CciWorkspaceStore.SCHEMA, currentDraft(),
                    samplingPlan(), List.copyOf(serialSections), editing);
        } catch (IllegalArgumentException incompleteMetadata) {
            return Document.unfinished(recoveryDraft(),
                    List.copyOf(serialSections), editing);
        }
    }

    private Map<Compartment, GeometryData> storedGeometry() {
        final Map<Compartment, GeometryData> stored = new EnumMap<>(
                Compartment.class);
        geometry.forEach((key, value) -> stored.put(key,
                new GeometryData(value.originalReference(),
                        value.referenceMirror(), value.observed(),
                        value.artifactExclusions(), value.currentMidline(),
                        value.artifactMirror(), value.cavity())));
        return stored;
    }

    private CciWorkspaceStore.EditingState editingState() {
        return new CciWorkspaceStore.EditingState(traceDraft(),
                List.copyOf(traceDrafts.values()));
    }

    private CciWorkspaceStore.UnfinishedRecoveryDraft recoveryDraft() {
        final var metadata = base.source().metadata();
        final var binding = new CciWorkspaceStore.SourceBinding(
                base.source().pixelSha256(), metadata.width(), metadata.height(),
                metadata.calibration(), sourcePlane());
        return new CciWorkspaceStore.UnfinishedRecoveryDraft(
                CciWorkspaceStore.UnfinishedRecoveryDraft.CURRENT_FORMAT_VERSION,
                binding, animalId.getText(), sectionId.getText(),
                (Integer) order.getValue(), (Side) injuredSide.getSelectedItem(),
                (SectionState) entryState.getSelectedItem(),
                sectionPosition.getText(), opticalZStep.getText(),
                cutThickness.getText(), anatomyReviewed.isSelected(),
                (AnatomyStatus) anatomyStatus.getSelectedItem(),
                (CciSeriesMeasurements.Method) samplingMethod.getSelectedItem(),
                interval.getText(), completeCoverage.isSelected(), storedGeometry(),
                planeReview);
    }

    private SamplingPlan samplingPlan() {
        final CciSeriesMeasurements.Method method =
                (CciSeriesMeasurements.Method) samplingMethod.getSelectedItem();
        if (method == CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM) {
            return SamplingPlan.equalInterval(number(interval.getText(),
                    "section interval", false), completeCoverage.isSelected());
        }
        return SamplingPlan.variablePositions(completeCoverage.isSelected());
    }

    private void addCurrentSection() {
        try {
            final SerialSection entry = currentSerialEntry();
            addSerialEntry(entry);
            status.setText("Recorded " + entry.state().name().toLowerCase()
                    + " section " + entry.sectionId() + " at order "
                    + entry.order() + ".");
        } catch (RuntimeException error) {
            status.setText(error.getMessage());
        }
    }

    private SerialSection currentSerialEntry() {
        final String animal = requireText(animalId.getText(), "Animal ID");
        final String section = requireText(sectionId.getText(), "Section ID");
        final int sampleOrder = (Integer) order.getValue();
        final Side side = (Side) injuredSide.getSelectedItem();
        final Double position = optionalNumber(sectionPosition,
                "sampled section position", true);
        final SectionState state = (SectionState) entryState.getSelectedItem();
        if (state == SectionState.MEASURED) {
            final CciSection domain = currentSection();
            final Draft stored = Draft.from(domain,
                    base.source().pixelSha256(), sourcePlane(), anatomyReviewed.isSelected(),
                    (AnatomyStatus) anatomyStatus.getSelectedItem()).withPlaneReview(planeReview);
            return SerialSection.measured(stored);
        }
        if (state == SectionState.MISSING) {
            return SerialSection.missing(animal, section, sampleOrder, side,
                    position, (AnatomyStatus) anatomyStatus.getSelectedItem());
        }
        return SerialSection.failed(animal, section, sampleOrder, side,
                position, (AnatomyStatus) anatomyStatus.getSelectedItem());
    }

    private void addSerialEntry(SerialSection entry) {
        final List<SerialSection> candidate = new ArrayList<>(serialSections);
        appendSerialEntry(candidate, entry);
        candidate.sort(java.util.Comparator.comparingInt(SerialSection::order));
        commitSeriesRecords(candidate, "serial section records changed");
    }

    private void replaceSelectedSection() {
        final int viewRow = sectionTable.getSelectedRow();
        if (viewRow < 0) {
            status.setText("Select a serial record to replace.");
            return;
        }
        try {
            final int row = sectionTable.convertRowIndexToModel(viewRow);
            final List<SerialSection> candidate = new ArrayList<>(serialSections);
            candidate.remove(row);
            final SerialSection replacement = currentSerialEntry();
            appendSerialEntry(candidate, replacement);
            candidate.sort(java.util.Comparator.comparingInt(SerialSection::order));
            commitSeriesRecords(candidate, "serial section record replaced");
            status.setText("Replaced serial record with " + replacement.sectionId()
                    + " at order " + replacement.order() + ".");
        } catch (RuntimeException error) {
            status.setText(error.getMessage());
        }
    }

    private void removeSelectedSection() {
        final int viewRow = sectionTable.getSelectedRow();
        if (viewRow < 0) return;
        final List<SerialSection> candidate = new ArrayList<>(serialSections);
        candidate.remove(sectionTable.convertRowIndexToModel(viewRow));
        commitSeriesRecords(candidate, "serial section records changed");
    }

    private void commitSeriesRecords(List<SerialSection> candidate, String reason) {
        final List<SerialSection> next = List.copyOf(candidate);
        if (next.equals(serialSections)) return;
        pushHistory(seriesUndo, List.copyOf(serialSections));
        seriesRedo.clear();
        serialSections.clear();
        serialSections.addAll(next);
        refreshSectionTable();
        markSerialRecordsChanged(reason);
        updateSeriesActionState();
    }

    private void undoSeriesEdit() {
        if (seriesUndo.isEmpty()) return;
        pushHistory(seriesRedo, List.copyOf(serialSections));
        serialSections.clear();
        serialSections.addAll(seriesUndo.pop());
        refreshSectionTable();
        markSerialRecordsChanged("series edit undone");
        updateSeriesActionState();
    }

    private void redoSeriesEdit() {
        if (seriesRedo.isEmpty()) return;
        pushHistory(seriesUndo, List.copyOf(serialSections));
        serialSections.clear();
        serialSections.addAll(seriesRedo.pop());
        refreshSectionTable();
        markSerialRecordsChanged("series edit redone");
        updateSeriesActionState();
    }

    private static <T> void pushHistory(Deque<T> history, T snapshot) {
        if (history.size() >= 100) history.removeLast();
        history.push(snapshot);
    }

    private void updateSeriesActionState() {
        if (undoSeriesAction == null || redoSeriesAction == null) return;
        final boolean editable = !closed && worker == null;
        undoSeriesAction.setEnabled(editable && !seriesUndo.isEmpty());
        redoSeriesAction.setEnabled(editable && !seriesRedo.isEmpty());
        final boolean selected = sectionTable != null && sectionTable.getSelectedRow() >= 0;
        replaceSectionAction.setEnabled(editable && selected);
    }

    private static void appendSerialEntry(List<SerialSection> sections,
            SerialSection entry) {
        if (entry.measuredDraft() != null) entry.measuredDraft().toDomain();
        final String currentAnimal = sections.isEmpty()
                ? entry.animalId() : sections.get(0).animalId();
        if (!currentAnimal.equals(entry.animalId())) {
            throw new IllegalArgumentException(
                    "A serial workspace cannot mix animal IDs");
        }
        if (!sections.isEmpty()
                && sections.get(0).injuredSide() != entry.injuredSide()) {
            throw new IllegalArgumentException(
                    "A serial workspace cannot mix injured sides");
        }
        if (sections.stream().anyMatch(existing ->
                existing.sectionId().equals(entry.sectionId())
                        || existing.order() == entry.order())) {
            throw new IllegalArgumentException(
                    "Section ID and sample order must be unique within the animal");
        }
        if (entry.sampledSectionPositionMicrons() != null
                && sections.stream().anyMatch(existing ->
                        existing.sampledSectionPositionMicrons() != null
                                && Double.compare(existing
                                        .sampledSectionPositionMicrons(),
                                        entry.sampledSectionPositionMicrons()) == 0)) {
            throw new IllegalArgumentException(
                    "Sampled section positions must be unique");
        }
        sections.add(entry);
    }

    private void refreshSectionTable() {
        sectionModel.setRowCount(0);
        for (SerialSection section : serialSections) {
            sectionModel.addRow(new Object[] {section.sectionId(),
                    section.order(), section.state(),
                    section.sampledSectionPositionMicrons(),
                    section.injuredSide(), section.anatomyStatus()});
        }
        updateSeriesActionState();
    }

    private void startCurrentMeasurement() { runCalculation(false, null); }
    private void startSeriesMeasurement() { runCalculation(true, null); }

    private void runCalculation(boolean serial, Path export) {
        if (worker != null || closed) return;
        final CciSection section;
        final SamplingPlan plan;
        final List<SerialSection> entries = List.copyOf(serialSections);
        final org.atlasalign.plugin.analysis.AlignmentPlaneContext planeAtStart = latestPlane();
        final List<CciWorkspaceStore.PlaneEvidence> planeEvidence = new ArrayList<>();
        try {
            ensureCurrentSource();
            section = serial ? null : currentSection();
            plan = serial ? samplingPlan() : null;
            if (serial && entries.isEmpty()) throw new IllegalArgumentException("Add section records first");
            if (!serial) planeEvidence.add(CciWorkspaceStore.PlaneEvidence.capture(currentDraft(), planeAtStart, true));
            else for (var entry : entries) if (entry.measuredDraft() != null) {
                var draft = entry.measuredDraft();
                boolean live = draft.sectionId().equals(base.sectionId()) && draft.sourcePixelSha256().equals(base.source().pixelSha256())
                        && draft.sourcePlane().equals(sourcePlane());
                planeEvidence.add(CciWorkspaceStore.PlaneEvidence.capture(draft, planeAtStart, live));
            }
        } catch (RuntimeException e) { status.setText(e.getMessage()); return; }
        final long token = ++generation;
        final var stop = new AtomicBoolean(); cancellation = stop; setBusy(true);
        status.setText(serial ? "Calculating serial-section coverage…" : "Measuring exact source pixels…");
        worker = new SwingWorker<Calculation, Integer>() {
            protected Calculation doInBackground() throws Exception {
                verifySourcePixels(); publish(5);
                final List<CompartmentResult> values = new ArrayList<>();
                final List<Summary> summaries = new ArrayList<>();
                if (!serial) { values.addAll(CciMeasurements.measure(section, stop::get)); publish(85); }
                else {
                    final List<SectionInput> inputs = new ArrayList<>();
                    for (int i = 0; i < entries.size(); i++) {
                        if (stop.get()) throw new CancellationException();
                        var entry = entries.get(i);
                        if (entry.state() == SectionState.MEASURED) {
                            if (!entry.anatomyReviewed()) throw new IllegalArgumentException("Unreviewed section: " + entry.sectionId());
                            var domain = entry.measuredDraft().toDomain();
                            var measured = CciMeasurements.measure(domain, stop::get);
                            values.addAll(measured); inputs.add(SectionInput.measured(domain, measured));
                        } else inputs.add(new SectionInput(entry.animalId(), entry.sectionId(), entry.order(),
                                entry.injuredSide(), entry.sampledSectionPositionMicrons(), entry.state(), List.of()));
                        publish(5 + 80 * (i + 1) / entries.size());
                    }
                    for (Compartment c : Compartment.values()) {
                        if (values.stream().anyMatch(v -> v.compartment() == c))
                            summaries.add(CciSeriesMeasurements.summarize(inputs, c, plan));
                    }
                    if (summaries.isEmpty()) throw new IllegalArgumentException("No measured compartments in the series");
                }
                verifySourcePixels(); publish(95);
                if (stop.get()) throw new CancellationException();
                // Publication happens on the EDT only after the revision/current-source guard below.
                return new Calculation(List.copyOf(values), List.copyOf(summaries));
            }
            protected void process(List<Integer> values) { if (generation == token) progress.setValue(values.get(values.size() - 1)); }
            protected void done() {
                if (closed || generation != token) return;
                worker = null; setBusy(false);
                try {
                    var result = get();
                    if (stop.get() || !sourceStillCurrent()) throw new CancellationException("Source changed; result discarded");
                    if (!Objects.equals(planeAtStart, latestPlane()))
                        throw new CancellationException("Alignment changed during calculation; check the cutting plane and calculate again");
                    if (export != null) {
                        if (serial) store.exportSeriesCsv(export, result.summaries(), planeEvidence); else store.exportSectionCsv(export, result.sections(), planeEvidence);
                    }
                    installSectionResults(result.sections(), serial);
                    if (serial) installSeriesResults(result.summaries(), entries, plan);
                    progress.setValue(100); progress.setString("Complete · 100% · " + String.format(java.util.Locale.ROOT, "%.1f s", (System.nanoTime() - started) / 1e9));
                    final int warningsColumn = resultModel.findColumn("Warnings");
                    for (int row = 0; row < resultModel.getRowCount(); row++) {
                        var existing = String.valueOf(resultModel.getValueAt(row, warningsColumn));
                        String notes = planeEvidence.stream().map(e -> e.sectionId() + ": " + e.status() + " — " + e.message()).distinct()
                                .collect(java.util.stream.Collectors.joining("; "));
                        resultModel.setValueAt(existing.isBlank() ? notes : existing + "; " + notes, row, warningsColumn);
                    }
                    status.setText(export == null ? "Calculation complete · geometric measurements; inspect coverage and cutting-plane warnings."
                            : "Exported " + export.getFileName());
                } catch (Exception e) { status.setText("CCI result not installed: " + rootMessage(e)); }
            }
        }; worker.execute();
    }

    private void installSectionResults(List<CompartmentResult> results,
            boolean serial) {
        resultModel.setRowCount(0);
        for (CompartmentResult result : results) {
            final long excluded = result.referenceExcludedPixels()
                    + result.observedExcludedPixels();
            final Object cavity = result.cavityPixelsBeforeExclusion() == null
                    ? "Not traced" : areaCell(result.cavityAreaMm2());
            resultModel.addRow(new Object[] {result.animalId(),
                    result.sectionId(), result.order(), result.compartment(),
                    areaCell(result.referenceAreaMm2()),
                    areaCell(result.observedAreaMm2()),
                    areaCell(result.signedPairedDifferenceMm2()),
                    areaCell(result.missingWithinMirrorAreaMm2()), excluded,
                    cavity, String.join("; ", result.warnings())});
        }
        hasSectionResults = !results.isEmpty();
        sectionResultsAreSerial = serial;
        sectionResultPanel.setVisible(hasSectionResults);
        sectionResultPanel.revalidate();
        if (results.isEmpty()) {
            sectionResultState.setText("No measured area rows are available.");
            currentSerialAreaMessage = null;
        } else if (serial) {
            sectionResultState.setText("Serial section area detail · every row retains its animal, section ID, and order. These are areas, not volumes.");
            currentSerialAreaMessage = sectionResultState.getText();
        } else {
            final CompartmentResult first = results.get(0);
            sectionResultState.setText("Current section area · " + first.animalId()
                    + " · " + first.sectionId() + " · order " + first.order()
                    + ". Area values are in mm²; serial volume is separate.");
            currentSerialAreaMessage = null;
        }
    }

    private void installSeriesResults(List<Summary> summaries,
            List<SerialSection> measuredSections, SamplingPlan plan) {
        seriesModel.setRowCount(0);
        for (Summary summary : summaries) {
            final boolean oneSection = summary.status()
                    == CciSeriesMeasurements.Status.AREA_ONLY;
            final boolean noSections = summary.status()
                    == CciSeriesMeasurements.Status.NO_MEASURED_SECTIONS;
            seriesModel.addRow(new Object[] {summary.animalId(),
                    summary.injuredSide(), summary.compartment(),
                    summary.method(), summary.status(),
                    summary.measuredSectionCount() + " / "
                            + summary.expectedSectionCount(),
                    summary.missingSectionCount(), summary.failedSectionCount(),
                    summary.unrepresentedOrderGapCount(),
                    summary.integratedAdjacentPairCount(),
                    summary.endpointConvention(),
                    summary.measuredSectionCount() == 1
                            ? areaCell(summary.singleSectionReferenceAreaMm2())
                            : noSections ? "Unavailable — no measured sections"
                                    : "See section area detail",
                    summary.measuredSectionCount() == 1
                            ? areaCell(summary.singleSectionObservedAreaMm2())
                            : noSections ? "Unavailable — no measured sections"
                                    : "See section area detail",
                    summary.measuredSectionCount() == 1
                            ? areaCell(summary.singleSectionSignedDifferenceMm2())
                            : noSections ? "Unavailable — no measured sections"
                                    : "See section area detail",
                    summary.measuredSectionCount() == 1
                            ? areaCell(summary.singleSectionMissingWithinMirrorAreaMm2())
                            : noSections ? "Unavailable — no measured sections"
                                    : "See section area detail",
                    volumeCell(summary.referenceVolumeMm3(), summary, oneSection),
                    volumeCell(summary.observedSparedVolumeMm3(), summary, oneSection),
                    volumeCell(summary.signedPairedDifferenceVolumeMm3(), summary, oneSection),
                    volumeCell(summary.missingWithinMirrorVolumeMm3(), summary, oneSection),
                    segmentVolumeCell(summary.observedSegmentReferenceVolumeMm3(), summary),
                    segmentVolumeCell(summary.observedSegmentSparedVolumeMm3(), summary),
                    segmentVolumeCell(summary.observedSegmentSignedDifferenceVolumeMm3(), summary),
                    segmentVolumeCell(summary.observedSegmentMissingWithinMirrorVolumeMm3(), summary),
                    String.join("; ", summary.warnings())});
        }
        hasSeriesResults = !summaries.isEmpty();
        if (summaries.isEmpty()) {
            seriesResultState.setText("No serial summary rows are available.");
            seriesResultRevision = null;
            currentSeriesResultMessage = null;
        } else {
            final Summary first = summaries.get(0);
            seriesResultState.setText("Calculation finished · coverage: "
                    + coverageDescription(first) + " · physical XY values: "
                    + (hasPhysicalValue(first) ? "available in listed fields" : "unavailable in listed fields")
                    + " · animal " + first.animalId() + " · "
                    + readableValue(first.method()) + " · "
                    + readableValue(first.endpointConvention()) + " · measured "
                    + first.measuredSectionCount() + "/" + first.expectedSectionCount()
                    + " · missing " + first.missingSectionCount() + " · unusable "
                    + first.failedSectionCount() + " · order gaps "
                    + first.unrepresentedOrderGapCount() + " · adjacent pairs "
                    + first.integratedAdjacentPairCount()
                    + ". Warnings and area-only scope are shown in the table.");
            seriesResultRevision = new SeriesInputRevision(measuredSections, plan);
            currentSeriesResultMessage = seriesResultState.getText();
            seriesStaleReason = "serial inputs changed";
            refreshSeriesResultRevision();
        }
    }

    private static String coverageDescription(Summary summary) {
        return switch (summary.status()) {
            case NO_MEASURED_SECTIONS -> "no measured sections";
            case AREA_ONLY -> "one measured section · area only";
            case COMPLETE_VOLUME -> "declared complete";
            case PARTIAL_COVERAGE -> "partial · available adjacent spans only";
        };
    }

    private static boolean hasPhysicalValue(Summary summary) {
        return summary.singleSectionReferenceAreaMm2() != null
                || summary.singleSectionObservedAreaMm2() != null
                || summary.singleSectionSignedDifferenceMm2() != null
                || summary.singleSectionMissingWithinMirrorAreaMm2() != null
                || summary.referenceVolumeMm3() != null
                || summary.observedSparedVolumeMm3() != null
                || summary.signedPairedDifferenceVolumeMm3() != null
                || summary.missingWithinMirrorVolumeMm3() != null
                || summary.observedSegmentReferenceVolumeMm3() != null
                || summary.observedSegmentSparedVolumeMm3() != null
                || summary.observedSegmentSignedDifferenceVolumeMm3() != null
                || summary.observedSegmentMissingWithinMirrorVolumeMm3() != null;
    }

    private static Object areaCell(Double value) {
        return value == null ? "Unavailable — physical XY area" : value;
    }

    private static Object volumeCell(Double value, Summary summary,
            boolean oneSection) {
        if (value != null) return value;
        if (oneSection) return "Not calculated — one measured section";
        return switch (summary.status()) {
            case NO_MEASURED_SECTIONS -> "Unavailable — no measured sections";
            case AREA_ONLY -> "Not calculated — one measured section";
            case COMPLETE_VOLUME -> "Unavailable — physical XY area";
            case PARTIAL_COVERAGE -> summary.method()
                    == CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM
                            ? "Unavailable — incomplete coverage"
                            : "Unavailable — see position and area warnings";
        };
    }

    private static Object segmentVolumeCell(Double value, Summary summary) {
        if (value != null) return value;
        if (summary.status() == CciSeriesMeasurements.Status.NO_MEASURED_SECTIONS) {
            return "Unavailable — no measured sections";
        }
        if (summary.integratedAdjacentPairCount() == 0) {
            return "Unavailable — no adjacent measured pair";
        }
        return "Unavailable — see position and area warnings";
    }

    private boolean chooseSave() {
        final SaveIssue issue = firstSaveIssue();
        if (issue != null) {
            refreshSaveReadiness();
            focusSaveIssue(issue);
        }
        final Document document;
        try {
            document = currentDocument();
        } catch (Exception error) {
            status.setText("Could not save CCI workspace: " + rootMessage(error)
                    + ". Geometry and unfinished strokes are retained.");
            return false;
        }
        final Path path = choosePath(true, "cci-workspace.json",
                "CCI workspace JSON");
        if (path == null) {
            return false;
        }
        try {
            store.save(path, document);
            savedBaseline = document;
            if (document.recoveryDraft() != null) {
                if (issue != null) focusSaveIssue(issue);
                status.setText("Saved unfinished CCI recovery draft: "
                        + path.getFileName() + ". Supply the required values before it can become a measured record.");
            } else {
                status.setText("Saved CCI workspace: " + path.getFileName());
            }
            return true;
        } catch (Exception error) {
            status.setText("Could not save CCI workspace: "
                    + rootMessage(error) + ". Geometry and unfinished strokes are retained.");
            return false;
        }
    }

    private void chooseOpen() {
        final Path path = choosePath(false, null, "CCI workspace JSON");
        if (path == null) return;
        try {
            final Document incoming = store.load(path);
            preflightRestore(incoming);
            if (hasUnsavedChanges()) {
                final DirtyOpenChoice choice = askDirtyOpenChoice();
                if (!shouldProceedWithDirtyOpen(choice, this::chooseSave)) return;
            }
            restore(incoming);
            status.setText("CCI workspace reopened. Generated and reviewed mirror geometry was restored as saved.");
        } catch (Exception error) {
            status.setText("Could not open CCI workspace: "
                    + rootMessage(error));
        }
    }

    public boolean hasUnsavedChanges() {
        return savedBaseline == null || !savedBaseline.equals(currentDocument());
    }

    private DirtyOpenChoice askDirtyOpenChoice() {
        final Object[] choices = {"Save current…", "Open without saving", "Cancel"};
        final int selected = javax.swing.JOptionPane.showOptionDialog(this,
                "This CCI workspace has unsaved geometry, recovery, metadata, or section-list changes.",
                "Unsaved CCI workspace", javax.swing.JOptionPane.DEFAULT_OPTION,
                javax.swing.JOptionPane.WARNING_MESSAGE, null, choices, choices[0]);
        return switch (selected) {
            case 0 -> DirtyOpenChoice.SAVE_CURRENT;
            case 1 -> DirtyOpenChoice.OPEN_WITHOUT_SAVING;
            default -> DirtyOpenChoice.CANCEL;
        };
    }

    private void chooseImport() {
        final Path path = choosePath(false, null, "CCI workspace JSON");
        if (path == null) {
            return;
        }
        try {
            importSections(store.load(path));
        } catch (Exception error) {
            status.setText("No sections imported; the section list is unchanged. "
                    + rootMessage(error));
        }
    }

    /** Validate the complete merge before changing the live serial workspace. */
    public void importSections(Document document) {
        if (closed || worker != null) {
            throw new IllegalStateException(
                    "Finish or cancel the active CCI calculation before importing sections");
        }
        if (document.recoveryDraft() != null
                && !sourceMatches(document.recoveryDraft().source())) {
            throw new IllegalArgumentException(
                    "Unfinished recovery belongs to different source pixels, calibration, or C/Z/T. No section records were imported.");
        }
        final List<SerialSection> merged = new ArrayList<>(serialSections);
        for (SerialSection entry : document.serialSections()) {
            appendSerialEntry(merged, entry);
        }
        SerialSection current = null;
        String draftNotice = "";
        if (document.recoveryDraft() != null) {
            draftNotice = " Unfinished recovery draft was not imported as a measured section.";
        } else {
            try {
                document.currentDraft().toDomain();
                current = SerialSection.measured(document.currentDraft());
            } catch (IllegalArgumentException unfinishedDraft) {
                draftNotice = " Current draft was not imported as a measured section: "
                        + rootMessage(unfinishedDraft) + ".";
            }
        }
        // A saved workspace commonly lists its current measured section too.
        // Only an exact duplicate of that record is redundant; merge conflicts
        // must escape validation instead of being mistaken for an unfinished draft.
        final SerialSection currentRecord = current;
        if (current != null && document.serialSections().stream().noneMatch(
                listed -> sameMeasuredRecord(listed, currentRecord))) {
            appendSerialEntry(merged, current);
        }
        merged.sort(java.util.Comparator.comparingInt(SerialSection::order));
        final int imported = merged.size() - serialSections.size();
        if (imported > 0) {
            commitSeriesRecords(merged, "serial section records imported");
        }
        status.setText("Loaded " + imported
                + " saved CCI section record(s). Source pixel identity and calibration are retained."
                + draftNotice);
    }

    private static boolean sameMeasuredRecord(SerialSection listed,
            SerialSection current) {
        return listed.equals(current)
                || listed.measuredDraft() != null
                && withoutUntouchedCompartments(listed.measuredDraft()).equals(
                        withoutUntouchedCompartments(current.measuredDraft()));
    }

    private static Draft withoutUntouchedCompartments(Draft draft) {
        final var authored = new EnumMap<Compartment, GeometryData>(Compartment.class);
        draft.compartments().forEach((compartment, geometry) -> {
            if (!geometry.untouched()) authored.put(compartment, geometry);
        });
        // Saving the current editor includes empty controls for the other
        // compartment. They are UI state, not a second measured geometry.
        return new Draft(draft.animalId(), draft.sectionId(), draft.order(),
                draft.injuredSide(), draft.sampledSectionPositionMicrons(),
                draft.opticalZStepMicrons(), draft.cutSectionThicknessMicrons(),
                draft.sourceWidth(), draft.sourceHeight(), draft.sourceCalibration(),
                draft.sourcePixelSha256(), draft.sourcePlane(), draft.anatomyReviewed(),
                draft.anatomyStatus(), authored, draft.planeReview());
    }

    private RestoreCandidate preflightRestore(Document document) {
        if (worker != null) {
            throw new IllegalStateException(
                    "Cancel the active CCI calculation before reopening a workspace");
        }
        Objects.requireNonNull(document, "document");
        final List<SerialSection> validatedSeries = new ArrayList<>();
        for (SerialSection entry : document.serialSections()) {
            appendSerialEntry(validatedSeries, entry);
        }
        final Draft draft = document.currentDraft();
        final CciWorkspaceStore.UnfinishedRecoveryDraft recovery = document.recoveryDraft();
        if (recovery == null) {
            if (!draft.sourcePixelSha256().equals(base.source().pixelSha256())
                    || draft.sourceWidth() != base.source().metadata().width()
                    || draft.sourceHeight() != base.source().metadata().height()
                    || !draft.sourceCalibration().equals(base.source().metadata().calibration())
                    || !draft.sourcePlane().equals(sourcePlane())) {
                throw new IllegalArgumentException(
                        "The current draft belongs to different source pixels. Use Load saved sections to import its series only.");
            }
        } else if (!sourceMatches(recovery.source())) {
            throw new IllegalArgumentException(
                    "Unfinished recovery belongs to different source pixels, calibration, or C/Z/T.");
        }
        if (document.editingState() != null) {
            var allDrafts = new ArrayList<>(document.editingState().retained());
            allDrafts.add(document.editingState().active());
            final int width = base.source().metadata().width();
            final int height = base.source().metadata().height();
            for (var d : allDrafts) {
                DrawRole.valueOf(d.role());
                DrawMode.valueOf(d.mode());
                RoiPartOperation.valueOf(d.operation());
                for (Point point : d.points()) {
                    validatePendingPoint(point, width, height);
                }
                validatePendingPoint(d.rectangleStart(), width, height);
                validatePendingPoint(d.midlineStart(), width, height);
            }
        }
        final Map<Compartment, GeometryData> savedGeometry = draft == null
                ? recovery.compartments() : draft.compartments();
        return new RestoreCandidate(draft, recovery, savedGeometry);
    }

    private static void validatePendingPoint(Point point, int width,
            int height) {
        if (point != null && (point.x() < 0 || point.y() < 0
                || point.x() >= width || point.y() >= height)) {
            throw new IllegalArgumentException(
                    "Unfinished CCI trace points must lie within the source pixel bounds. The open workspace was left unchanged.");
        }
    }

    public void restore(Document document) {
        final RestoreCandidate candidate = preflightRestore(document);
        final Draft draft = candidate.draft();
        final CciWorkspaceStore.UnfinishedRecoveryDraft recovery =
                candidate.recovery();
        final Map<Compartment, GeometryData> savedGeometry =
                candidate.savedGeometry();
        restoring = true;
        if (draft != null) {
            animalId.setText(draft.animalId());
            sectionId.setText(draft.sectionId());
            order.setValue(draft.order());
            injuredSide.setSelectedItem(draft.injuredSide());
            sectionPosition.setText(text(draft.sampledSectionPositionMicrons()));
            opticalZStep.setText(text(draft.opticalZStepMicrons()));
            cutThickness.setText(text(draft.cutSectionThicknessMicrons()));
            anatomyReviewed.setSelected(draft.anatomyReviewed());
            anatomyStatus.setSelectedItem(draft.anatomyStatus());
            planeReview = draft.planeReview();
            samplingMethod.setSelectedItem(document.samplingPlan().method());
            interval.setText(document.samplingPlan().intervalMicrons() == null
                    ? "" : text(document.samplingPlan().intervalMicrons()));
            completeCoverage.setSelected(document.samplingPlan().completeCoverage());
        } else {
            animalId.setText(recovery.animalIdText());
            sectionId.setText(recovery.sectionIdText());
            order.setValue(recovery.order());
            injuredSide.setSelectedItem(recovery.injuredSide());
            entryState.setSelectedItem(recovery.entryState());
            sectionPosition.setText(recovery.sampledPositionText());
            opticalZStep.setText(recovery.opticalZStepText());
            cutThickness.setText(recovery.cutThicknessText());
            anatomyReviewed.setSelected(recovery.anatomyReviewed());
            anatomyStatus.setSelectedItem(recovery.anatomyStatus());
            planeReview = recovery.planeReview();
            samplingMethod.setSelectedItem(recovery.samplingMethod());
            interval.setText(recovery.intervalText());
            completeCoverage.setSelected(recovery.completeCoverage());
        }
        planeAssessment.setSelectedItem(planeReview.assessment());
        planeNotes.setText(planeReview.notes());
        lastPlaneWarning = ""; refreshPlaneReview();
        if (planeReview.assessment() != CciPlaneReview.Assessment.NOT_CHECKED
                && !planeReview.current(latestPlane(), base.selection().firstSlice(), base.selection().frame())) anatomyReviewed.setSelected(false);
        geometry.clear();
        for (Compartment item : Compartment.values()) {
            final GeometryData saved = savedGeometry.get(item);
            geometry.put(item, saved == null ? GeometryDraft.empty()
                    : new GeometryDraft(saved.originalReferenceGeometry(),
                            saved.referenceMirror(),
                            saved.observedInjuredFootprint(),
                            saved.artifactExclusions(), saved.currentMidline(),
                            saved.artifactExclusionMirror(),
                            saved.lesionOrCavity()));
        }
        serialSections.clear();
        serialSections.addAll(document.serialSections());
        refreshSectionTable();
        resultModel.setRowCount(0);
        sectionResultPanel.setVisible(false);
        sectionResultPanel.revalidate();
        seriesModel.setRowCount(0);
        hasSectionResults = false;
        sectionResultsAreSerial = false;
        hasSeriesResults = false;
        seriesResultRevision = null;
        currentSeriesResultMessage = null;
        currentSerialAreaMessage = null;
        seriesUndo.clear();
        seriesRedo.clear();
        sectionResultState.setText("No area results calculated for this workspace.");
        seriesResultState.setText("No serial summary calculated for this section list.");
        pendingMirrorRebuild = null;
        undo.clear(); redo.clear(); traceDrafts.clear(); pendingPoints.clear(); rectangleStart = null; firstMidlinePoint = null;
        var editing = document.editingState();
        if (editing != null) {
            for (var d : editing.retained()) traceDrafts.put(traceKey(d), d);
            var d = editing.active(); drawingCompartment = d.compartment(); compartment.setSelectedItem(d.compartment());
            activeRole = DrawRole.valueOf(d.role()); drawRole.setSelectedItem(activeRole);
            activeDrawMode = DrawMode.valueOf(d.mode()); drawMode.setSelectedItem(activeDrawMode);
            activeOperation = RoiPartOperation.valueOf(d.operation()); polygonOperation.setSelectedItem(activeOperation);
            pendingPoints.addAll(d.points()); rectangleStart = d.rectangleStart(); firstMidlinePoint = d.midlineStart();
        }
        restoring = false; updateHint(); refreshSaveReadiness();
        updateSeriesActionState();
        refreshGeometryContext(); updateTraceActionState(); canvas.repaint();
        savedBaseline = currentDocument();
    }

    private boolean sourceMatches(CciWorkspaceStore.SourceBinding binding) {
        final var metadata = base.source().metadata();
        return binding.sourcePixelSha256().equals(base.source().pixelSha256())
                && binding.width() == metadata.width()
                && binding.height() == metadata.height()
                && binding.calibration().equals(metadata.calibration())
                && binding.sourcePlane().equals(sourcePlane());
    }

    private void chooseSectionExport() {
        final Path path = choosePath(true, "cci-section-results.csv", "CSV file");
        if (path != null) runCalculation(false, path);
    }
    private void chooseSeriesExport() {
        final Path path = choosePath(true, "cci-series-summary.csv", "CSV file");
        if (path != null) runCalculation(true, path);
    }

    private Path choosePath(boolean save, String suggestedName, String label) {
        final JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(save ? "Save " + label : "Open " + label);
        chooser.setFileFilter(new FileNameExtensionFilter(label,
                label.toLowerCase(java.util.Locale.ROOT).contains("csv")
                        ? new String[] {"csv"} : new String[] {"json"}));
        if (save && suggestedName != null) {
            chooser.setSelectedFile(Path.of(suggestedName).toFile());
        }
        final int response = save ? chooser.showSaveDialog(this)
                : chooser.showOpenDialog(this);
        if (response != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        Path selected = chooser.getSelectedFile().toPath();
        if (save && !selected.getFileName().toString().contains(".")) {
            selected = selected.resolveSibling(selected.getFileName() + (label
                    .toLowerCase(java.util.Locale.ROOT).contains("csv")
                            ? ".csv" : ".json"));
        }
        if (save && java.nio.file.Files.exists(selected) && javax.swing.JOptionPane.showConfirmDialog(this,
                "Replace this saved file?", "Existing file", javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return null;
        return selected;
    }

    private void ensureCurrentSource() {
        if (!sourceStillCurrent()) {
            throw new IllegalArgumentException(inputScopeWarning());
        }
    }

    private String inputScopeWarning() {
        return "Input settings changed. These CCI outlines still belong to C"
                + base.selection().channels().get(0).sourceChannel() + " / Z"
                + base.selection().firstSlice() + " / T" + base.selection().frame()
                + ". Restore the original Input settings to continue, or save this CCI workspace and reopen Analyze for the new input. Outlines are retained; calculation and plane assessment are blocked.";
    }

    private boolean sourceStillCurrent() {
        try {
            final AnalysisJob current = capture.get();
            return current.source().equals(base.source())
                    && current.sectionId().equals(base.sectionId())
                    && current.sourceContext().equals(base.sourceContext())
                    && current.selection().equals(base.selection());
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void setBusy(boolean busy) {
        enableEditing(this, !busy);
        progress.setVisible(busy);
        if (busy) { started = System.nanoTime(); progress.setValue(0); elapsed.start(); }
        else { elapsed.stop(); progress.setString(progress.getValue() + "% · " + String.format(java.util.Locale.ROOT, "%.1f s", (System.nanoTime() - started) / 1e9)); }
        if (busy) {
            final JButton cancel = button("Cancel CCI calculation",
                    "cciCancelCalculation");
            cancel.addActionListener(event -> cancelCalculation());
            final JPanel footer = (JPanel) getComponent(getComponentCount() - 1);
            footer.add(cancel, BorderLayout.EAST);
            footer.revalidate();
        } else {
            cancelCalculationButtonCleanup();
            findCheckPlaneButton(this);
            updateTraceActionState();
            updateSeriesActionState();
        }
    }
    private void findCheckPlaneButton(java.awt.Container container) {
        for (var component : container.getComponents()) {
            if ("cciCheckCuttingPlane".equals(component.getName())) component.setEnabled(checkCuttingPlane != null);
            if (component instanceof java.awt.Container child) findCheckPlaneButton(child);
        }
    }
    private static void enableEditing(java.awt.Container container, boolean enabled) {
        for (var c : container.getComponents()) {
            if (c instanceof JButton || c instanceof JTextField || c instanceof JComboBox<?> || c instanceof JCheckBox || c instanceof JSpinner)
                c.setEnabled(enabled);
            if (c instanceof java.awt.Container child) enableEditing(child, enabled);
        }
    }
    private void verifySourcePixels() {
        if (!source.snapshot().equals(base.source())) throw new IllegalStateException("Source pixels or metadata changed; no CCI result was installed");
    }

    private void cancelCalculationButtonCleanup() {
        final JPanel footer = (JPanel) getComponent(getComponentCount() - 1);
        final java.awt.Component east = ((BorderLayout) footer.getLayout())
                .getLayoutComponent(BorderLayout.EAST);
        if (east != null) {
            footer.remove(east);
            footer.revalidate();
            footer.repaint();
        }
    }

    private void cancelCalculation() {
        if (cancellation != null) {
            cancellation.set(true);
        }
        if (worker != null) {
            worker.cancel(true);
            worker = null;
        }
        generation++;
        setBusy(false);
        status.setText("CCI calculation cancelled.");
    }

    public boolean busy() { return worker != null; }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true; elapsed.stop();
        if (cancellation != null) {
            cancellation.set(true);
        }
        if (worker != null) {
            worker.cancel(true);
            worker = null;
        }
        generation++;
    }

    private static JButton buttonAction(String text, String name,
            Runnable action) {
        final JButton button = button(text, name);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static JButton button(String text, String name) {
        final JButton button = new JButton(text);
        button.setName(name);
        return button;
    }

    private static JPanel row(java.awt.Component... components) {
        final JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
        for (java.awt.Component component : components) {
            panel.add(component);
        }
        return panel;
    }

    private static JTextField field(String name, int columns) {
        final JTextField field = new JTextField(columns);
        field.setName(name);
        return field;
    }

    private static DefaultTableModel readOnlyModel(Object... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    private static Polygon rectangle(String id, Point first, Point second) {
        final double left = Math.min(first.x(), second.x());
        final double right = Math.max(first.x(), second.x());
        final double top = Math.min(first.y(), second.y());
        final double bottom = Math.max(first.y(), second.y());
        return new Polygon(id, List.of(new Point(left, top),
                new Point(right, top), new Point(right, bottom),
                new Point(left, bottom)));
    }

    private static String requireText(String value, String label) {
        final String text = Objects.requireNonNull(value, label).trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return text;
    }

    private static Double optionalNumber(JTextField field, String label,
            boolean allowZero) {
        return field.getText().isBlank() ? null
                : number(field.getText(), label, allowZero);
    }

    private static double number(String text, String label,
            boolean allowZero) {
        try {
            final double value = Double.parseDouble(text.trim());
            if (!Double.isFinite(value)
                    || (allowZero ? value < 0 : value <= 0)) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(label
                    + (allowZero ? " must be a finite non-negative number"
                            : " must be a finite positive number"));
        }
    }

    private static String text(Double value) {
        return value == null ? "" : Double.toString(value);
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return Objects.requireNonNullElse(root.getMessage(),
                root.getClass().getSimpleName());
    }

    private final class CciCanvas extends JPanel {
        private BufferedImage image;
        private Point dragPoint;
        private boolean movedVertex;
        private double drawnScale = 1.0;
        private double imageX;
        private double imageY;

        CciCanvas() {
            setPreferredSize(new Dimension(720, 540));
            setBackground(new Color(25, 28, 32));
            setBorder(BorderFactory.createLineBorder(new Color(100, 106, 114)));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    if (worker != null) return;
                    final Point point = sourcePoint(event.getX(), event.getY());
                    if (point == null) {
                        return;
                    }
                    if (activeRole == DrawRole.EDIT_MIRROR) {
                        dragPoint = point; movedVertex = false;
                        startVertexDrag(point);
                    } else if (SwingUtilities.isLeftMouseButton(event)) {
                        addPoint(point);
                    }
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    dragPoint = null;
                    selectedVertex = null;
                }
            });
            addMouseMotionListener(new MouseMotionAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    if (worker != null) return;
                    if (activeRole == DrawRole.EDIT_MIRROR
                            && selectedVertex != null) {
                        final Point point = sourcePoint(event.getX(),
                                event.getY());
                        if (point != null) {
                            if (!movedVertex && !point.equals(dragPoint)) { pushUndo(); movedVertex = true; }
                            if (movedVertex) moveSelectedVertex(point);
                        }
                    }
                }
            });
        }

        void setImage(BufferedImage updated) {
            image = updated;
            repaint();
        }

        double scale() {
            return drawnScale;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            final Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            if (image == null) {
                g.setColor(Color.WHITE);
                g.drawString("Source pixels are not available", 20, 30);
                g.dispose();
                return;
            }
            updateImageTransform();
            final int sourceWidth = base.source().metadata().width(), sourceHeight = base.source().metadata().height();
            g.drawImage(image, (int) Math.round(imageX),
                    (int) Math.round(imageY),
                    (int) Math.round(sourceWidth * drawnScale),
                    (int) Math.round(sourceHeight * drawnScale), null);
            final GeometryDraft draft = activeGeometry();
            if (draft.originalReference() != null) {
                drawShape(g, draft.originalReference(), new Color(255, 215, 0),
                        new BasicStroke(1.5f, BasicStroke.CAP_ROUND,
                                BasicStroke.JOIN_ROUND, 10,
                                new float[] {7, 4}, 0), false);
            }
            if (draft.referenceMirror() != null) {
                drawShape(g, draft.referenceMirror().generatedMirror(),
                        new Color(30, 200, 240),
                        new BasicStroke(1.3f, BasicStroke.CAP_ROUND,
                                BasicStroke.JOIN_ROUND, 10,
                                new float[] {5, 4}, 0), false);
                drawShape(g, draft.referenceMirror().reviewedGeometry(),
                        new Color(80, 255, 120), new BasicStroke(2f), true);
                if (!draft.referenceMirror().warning().isBlank()) {
                    g.setColor(new Color(255, 190, 50));
                    g.drawString("Pixel-space mirror · inspect calibration warning",
                            10, getHeight() - 14);
                }
            }
            if (draft.observed() != null) {
                drawShape(g, draft.observed(), new Color(255, 90, 90),
                        new BasicStroke(2f), true);
            }
            if (draft.referenceMirror() != null && draft.observed() != null) {
                var missing = displayArea(draft.referenceMirror().reviewedGeometry());
                missing.subtract(displayArea(draft.observed())); missing.subtract(displayArea(draft.artifactExclusions()));
                g.setColor(new Color(255, 70, 200, 95)); g.fill(missing);
                g.setColor(Color.WHITE); g.drawString("Pink shade: missing inside reviewed mirror (excluding artifacts)", 12, 18);
            }
            if (draft.artifactExclusions() != null) {
                drawShape(g, draft.artifactExclusions(),
                        new Color(255, 160, 35), new BasicStroke(1.7f), false);
            }
            if (draft.cavity() != null) {
                drawShape(g, draft.cavity(), new Color(255, 70, 220),
                        new BasicStroke(1.7f), false);
            }
            if (draft.currentMidline() != null) {
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(1.2f,
                        BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10,
                        new float[] {4, 4}, 0));
                final Point first = draft.currentMidline().first();
                final Point second = draft.currentMidline().second();
                g.drawLine(displayX(first.x()), displayY(first.y()),
                        displayX(second.x()), displayY(second.y()));
            }
            if (pendingMirrorRebuild != null
                    && pendingMirrorRebuild.compartment() == activeCompartment()) {
                final BasicStroke previewStroke = new BasicStroke(2.0f,
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10,
                        new float[] {3, 3}, 0);
                drawShape(g, pendingMirrorRebuild.referenceMirror().generatedMirror(),
                        new Color(210, 120, 255), previewStroke, false);
                drawShape(g, pendingMirrorRebuild.artifactMirror().reviewedGeometry(),
                        new Color(255, 210, 80), previewStroke, false);
                g.setColor(new Color(225, 170, 255));
                g.drawString("Dashed violet: proposed rebuilt reference mirror", 12, 36);
            }
            if (pendingTraceSuggestion != null
                    && pendingTraceSuggestion.compartment() == activeCompartment()) {
                final var suggestion = pendingTraceSuggestion.suggestion();
                final BasicStroke proposalStroke = new BasicStroke(2.2f,
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10,
                        new float[] {3, 3}, 0);
                if (suggestion.referenceSource() != null) {
                    drawShape(g, suggestion.referenceSource(),
                            new Color(255, 218, 60), proposalStroke, false);
                }
                if (suggestion.mirroredReference() != null) {
                    drawShape(g, suggestion.mirroredReference()
                                    .generatedMirror(),
                            new Color(40, 235, 255), proposalStroke, false);
                }
                drawShape(g, suggestion.observed(),
                        new Color(255, 85, 135), proposalStroke, false);
                if (suggestion.proposedMidline() != null) {
                    final Midline proposed = suggestion.proposedMidline();
                    g.setColor(new Color(255, 255, 255));
                    g.setStroke(proposalStroke);
                    g.drawLine(displayX(proposed.first().x()),
                            displayY(proposed.first().y()),
                            displayX(proposed.second().x()),
                            displayY(proposed.second().y()));
                }
                g.setColor(new Color(255, 255, 255));
                g.drawString("Dashed outlines: preview proposal · not applied or accepted",
                        12, 54);
            }
            drawPending(g);
            if (activeRole == DrawRole.EDIT_MIRROR
                    && draft.referenceMirror() != null) {
                drawVertices(g, draft.referenceMirror().reviewedGeometry());
            }
            g.dispose();
        }

        private void drawShape(Graphics2D g, Shape shape, Color color,
                BasicStroke stroke, boolean fill) {
            if (shape == null) {
                return;
            }
            g.setStroke(stroke);
            g.setColor(color);
            var area = displayArea(shape);
            if (fill) {
                g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 45)); g.fill(area); g.setColor(color);
            }
            g.draw(area);
        }
        private java.awt.geom.Area displayArea(Shape shape) {
            var area = new java.awt.geom.Area();
            if (shape != null) {
                for (var polygon : shape.additions()) area.add(new java.awt.geom.Area(path(polygon)));
                for (var polygon : shape.exclusions()) area.subtract(new java.awt.geom.Area(path(polygon)));
            }
            return area;
        }

        private Path2D path(Polygon polygon) {
            final Path2D.Double path = new Path2D.Double();
            for (int index = 0; index < polygon.vertices().size(); index++) {
                final Point point = polygon.vertices().get(index);
                if (index == 0) {
                    path.moveTo(displayX(point.x()), displayY(point.y()));
                } else {
                    path.lineTo(displayX(point.x()), displayY(point.y()));
                }
            }
            path.closePath();
            return path;
        }

        private void drawVertices(Graphics2D g, Shape shape) {
            g.setColor(Color.WHITE);
            for (Polygon polygon : shape.additions()) {
                drawVertices(g, polygon);
            }
            for (Polygon polygon : shape.exclusions()) {
                drawVertices(g, polygon);
            }
        }

        private void drawVertices(Graphics2D g, Polygon polygon) {
            for (Point point : polygon.vertices()) {
                final int x = displayX(point.x());
                final int y = displayY(point.y());
                g.fillOval(x - 4, y - 4, 8, 8);
                g.setColor(Color.BLACK);
                g.drawOval(x - 4, y - 4, 8, 8);
                g.setColor(Color.WHITE);
            }
        }

        private void drawPending(Graphics2D g) {
            if (pendingPoints.isEmpty() && rectangleStart == null
                    && firstMidlinePoint == null) {
                return;
            }
            g.setColor(Color.YELLOW);
            g.setStroke(new BasicStroke(1.5f));
            Point previous = null;
            for (Point point : pendingPoints) {
                final int x = displayX(point.x());
                final int y = displayY(point.y());
                g.fillOval(x - 3, y - 3, 6, 6);
                if (previous != null) {
                    g.drawLine(displayX(previous.x()), displayY(previous.y()),
                            x, y);
                }
                previous = point;
            }
            if (firstMidlinePoint != null) {
                final int x = displayX(firstMidlinePoint.x());
                final int y = displayY(firstMidlinePoint.y());
                g.fillOval(x - 4, y - 4, 8, 8);
            }
        }

        private int displayX(double sourceX) {
            return (int) Math.round(imageX + (sourceX + .5) * drawnScale);
        }

        private int displayY(double sourceY) {
            return (int) Math.round(imageY + (sourceY + .5) * drawnScale);
        }

        private Point sourcePoint(int screenX, int screenY) {
            if (image == null) {
                return null;
            }
            // A click can arrive before the first paint after layout/resize. Keep
            // hit-testing on the current source-to-canvas transform instead of
            // using the last paint's stale (or initial) scale and offset.
            updateImageTransform();
            if (drawnScale <= 0) return null;
            final double x = (screenX - imageX) / drawnScale - .5;
            final double y = (screenY - imageY) / drawnScale - .5;
            if (x < 0 || y < 0 || x >= base.source().metadata().width()
                    || y >= base.source().metadata().height()) {
                return null;
            }
            return new Point(x, y);
        }

        private void updateImageTransform() {
            final int sourceWidth = base.source().metadata().width();
            final int sourceHeight = base.source().metadata().height();
            final double sx = (getWidth() - 24.0) / sourceWidth;
            final double sy = (getHeight() - 24.0) / sourceHeight;
            drawnScale = Math.max(0.00001, Math.min(sx, sy));
            imageX = (getWidth() - sourceWidth * drawnScale) * .5;
            imageY = (getHeight() - sourceHeight * drawnScale) * .5;
        }
    }
}
