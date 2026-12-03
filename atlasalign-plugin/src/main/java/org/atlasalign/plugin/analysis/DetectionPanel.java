package org.atlasalign.plugin.analysis;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.analysis.AnalysisSelection;

/** Setup → predict → review. All state remains here when another analysis tab is selected. */
public final class DetectionPanel extends JPanel implements AutoCloseable {
    private static final int REVIEW_CANVAS_MIN_HEIGHT = 112;
    private static final int REVIEW_OBJECTS_MIN_HEIGHT = 120;
    enum Goal {
        CELL_COUNTS("Individual cell counts"), MARKER_AREA("Marker-positive area");
        private final String label;
        Goal(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
    @FunctionalInterface interface TrainingPreparer {
        DetectionTrainingHandoff.Prepared prepare(AnalysisJob job, SourcePixelReader source, Path parent,
                java.util.function.BooleanSupplier cancelled) throws Exception;
    }
    @FunctionalInterface interface TrainingLauncher { long launch(String executable) throws Exception; }

    private final Supplier<AnalysisJob> capture;
    private final Predicate<AnalysisJob> current;
    private final SourcePixelReader source;
    private final Consumer<AnalysisJob> installObjects;
    private final JTextField name = field("New acquisition preset", "detectionPresetName");
    private final JTextField executable = field("", "detectionExecutable");
    private final JTextField pixelModel = field("", "detectionPixelModel"), objectModel = field("", "detectionObjectModel");
    private final JComboBox<Goal> goal = new JComboBox<>(Goal.values());
    private final JTextArea modelGuidance = text("");
    private final JTextArea readiness = text("");
    private final JTextArea exportGuidance = text("");
    private final JToggleButton advancedToggle = new JToggleButton("Advanced settings…");
    private final JButton previewButton = button("Preview field…", "detectionPreview", () -> chooseRun(true));
    private final JButton runButton = button("Run selected ROIs…", "detectionRun", () -> chooseRun(false));
    private final JTextArea previewAreaSummary = text("Preview uses a central field of up to 256 × 256 pixels. Choose an area to test a different part of the image.");
    private AnalysisJob previewAreaJob;
    private SourcePixelReader.Bounds previewArea;
    private final JButton exportCountsButton = button("Export reviewed cell counts…", "detectionExportCounts", this::exportCounts);
    private final JTextArea recipe = new JTextArea(3, 30);
    private final JTextArea inputSummary = new JTextArea(8, 50);
    private final JCheckBox classFiltering = new JCheckBox("Enable object-category filtering (requires a GUI-configured object class table)");
    private final JSpinner positiveClass = new JSpinner(new SpinnerNumberModel(1, 1, 32, 1));
    private final JSpinner threshold = new JSpinner(new SpinnerNumberModel(.5, .01, 1, .05));
    private final JSpinner threads = new JSpinner(new SpinnerNumberModel(4, 1, 64, 1));
    private final JSpinner memory = new JSpinner(new SpinnerNumberModel(4096, 512, 131072, 512));
    private final JSpinner maxInput = new JSpinner(new SpinnerNumberModel(64, 1, 512, 16));
    private final JCheckBox compatible = new JCheckBox("I checked that these models match this type of image");
    private final JTextArea status = text("Choose a saved model, then preview a small field.");
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final List<JComponent> controls = new ArrayList<>();
    private final JButton cancel = button("Cancel", "detectionCancel", () -> cancel());
    private final DefaultTableModel tableModel = new DefaultTableModel(new Object[]{"Object", "Decision", "Predicted class", "Raw class scores", "X", "Y", "Z", "Boundary"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTable table = new JTable(tableModel);
    private final JLabel reviewStatus = new JLabel("No prediction loaded");
    private final DefaultListModel<String> categoryModel = new DefaultListModel<>();
    private final JList<String> categories = new JList<>(categoryModel);
    private final JSpinner plane = new JSpinner(new SpinnerNumberModel(1, 1, 1, 1));
    private final JCheckBox addPoint = new JCheckBox("Add missing centre");
    private final JToggleButton reviewPan = new JToggleButton("Pan");
    private final JLabel reviewZoom = new JLabel("Fit");
    private final JPanel categoryControls = new JPanel(new BorderLayout(5, 4));
    private final JToggleButton categoryToggle = new JToggleButton("Category suggestions unavailable");
    private final PredictionCanvas canvas = new PredictionCanvas();
    private final JTabbedPane tabs = new JTabbedPane();
    private final JLabel stepLabel = new JLabel("Step 1 of 5 · Input");
    private final JButton stepBack = button("Back", "detectionStepBack", () -> navigateStep(tabs.getSelectedIndex() - 1));
    private final JButton stepNext = button("Next", "detectionStepNext", () -> navigateStep(tabs.getSelectedIndex() + 1));
    private final JButton acceptInteriorButton = button("Accept non-boundary (manual review)", "detectionAcceptAll", this::acceptInterior);
    private final JTextArea resultSummary = text("No prediction loaded");
    private final JTextArea reviewScope = new JTextArea();
    private final JTextArea resultsScope = new JTextArea();
    private final JToggleButton signalToggle = new JToggleButton("Show marker-area measurements…");
    private final JPanel signalDetails = new JPanel(new BorderLayout());
    private final DefaultTableModel signalModel = new DefaultTableModel(new Object[]{"ROI", "Region", "Side", "Positive pixels", "Valid pixels", "Positive area (mm²)", "Positive volume (mm³)"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTable signalTable = new JTable(signalModel);
    private final TrainingPreparer trainingPreparer;
    private final TrainingLauncher trainingLauncher;
    private Runnable openInput = () -> { }, openResults = () -> { };
    private Function<AnalysisJob, Boolean> countExporter;
    private DetectionCategoryPreset pendingCategoryPreset;
    private DetectionPreset preset;
    private DetectionService.Result result;
    private DetectionReview review;
    private AtomicBoolean stop;
    private SwingWorker<?, ?> worker;
    private boolean closed, loadingPreset, controlsBusy;
    private long generation, started;
    private String stage = "Ready";
    private String lastInputModeIssue = "";
    private double fraction;
    private final Timer timer = new Timer(200, e -> showProgress());
    private NumericNpy.Array raw, labels, probabilities;
    private Path outputFolder;
    private final DefaultTableModel batchModel = new DefaultTableModel(new Object[]{"Animal", "Section", "Preset", "Status", "Result / error"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTable batchTable = new JTable(batchModel);

    public DetectionPanel(Supplier<AnalysisJob> capture, Predicate<AnalysisJob> current, SourcePixelReader source,
            Consumer<AnalysisJob> installObjects) {
        this(capture, current, source, installObjects, DetectionTrainingHandoff::prepare,
                executable -> DetectionTrainingHandoff.launchIlastik(executable).pid());
    }

    DetectionPanel(Supplier<AnalysisJob> capture, Predicate<AnalysisJob> current, SourcePixelReader source,
            Consumer<AnalysisJob> installObjects, TrainingPreparer trainingPreparer, TrainingLauncher trainingLauncher) {
        super(new BorderLayout(8, 8)); this.capture = capture; this.current = current; this.source = source; this.installObjects = installObjects;
        this.trainingPreparer = Objects.requireNonNull(trainingPreparer);
        this.trainingLauncher = Objects.requireNonNull(trainingLauncher);
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        status.setName("detectionStatus");
        goal.setName("detectionGoal"); modelGuidance.setName("detectionModelGuidance");
        readiness.setName("detectionReadiness"); exportGuidance.setName("detectionExportGuidance");
        compatible.setToolTipText("Check the same channel order and marker names, 2D or 3D input, physical pixel size and preprocessing used for training. AtlasAlign never rescales the source to fit a model.");
        tabs.setName("detectionTabs");
        executable.setText(discoverExecutable()); recipe.setLineWrap(true); recipe.setWrapStyleWord(true); recipe.setName("detectionRecipe");
        positiveClass.setName("detectionPositiveClass"); threshold.setName("detectionThreshold"); compatible.setName("detectionCompatible");
        classFiltering.setName("detectionClassFiltering");
        inputSummary.setName("detectionInputSummary"); inputSummary.setEditable(false); inputSummary.setLineWrap(true); inputSummary.setWrapStyleWord(true);
        final JPanel inputStep = new JPanel(new BorderLayout(8, 8));
        inputStep.add(text("Detection uses the shared Analysis Input as its source of truth. The input remains available while you move between steps."), BorderLayout.NORTH);
        inputStep.add(new JScrollPane(inputSummary), BorderLayout.CENTER);
        inputStep.add(row(button("Edit input and ROIs…", "detectionEditInput", () -> openInput.run())), BorderLayout.SOUTH);
        tabs.addTab("1  Input", inputStep);
        final JPanel advanced = stack(labelled("Preset name", name), pathRow("Installed ilastik program", executable),
                text("On macOS choose Contents/MacOS/ilastik inside your ilastik app. The program is normally found automatically."),
                row(new JLabel("Stained-pixel class number"), positiveClass, new JLabel("Probability threshold"), threshold),
                text("Use the class number from Pixel Classification (first class = 1). The threshold decides which predicted pixels are positive; it is not a confidence score for a cell."),
                classFiltering,
                row(new JLabel("CPU threads"), threads, new JLabel("Memory (MiB)"), memory, new JLabel("Input limit (MiB)"), maxInput));
        advanced.setName("detectionAdvancedSettings"); advanced.setVisible(false);
        advancedToggle.setName("detectionAdvancedToggle");
        advancedToggle.addActionListener(e -> { advanced.setVisible(advancedToggle.isSelected()); advancedToggle.setText(advancedToggle.isSelected() ? "Hide advanced settings" : "Advanced settings…"); revalidate(); repaint(); });
        final JPanel form = stack(labelled("What do you want to measure?", goal), modelGuidance,
                pathRow("1. Signal model — Pixel Classification (.ilp)", pixelModel),
                pathRow("2. Cell model — Object Classification (.ilp)", objectModel),
                compatible, labelled("Training / image notes (required)", new JScrollPane(recipe)), advancedToggle, advanced);
        final JPanel modelStep = new JPanel(new BorderLayout(6, 6));
        modelStep.add(new JScrollPane(form));
        final JPanel modelActions = new JPanel(new GridLayout(0, 1, 0, 4)); modelActions.setName("detectionModelActions");
        modelActions.add(row(button("Open preset…", "detectionOpenPreset", this::openPreset),
                button("Save preset…", "detectionSavePreset", this::savePreset), button("Show me", "detectionHelp", this::help)));
        modelActions.add(button("Train a model in ilastik…", "detectionTrainingHandoff", this::prepareTraining));
        modelActions.add(text("Creates a separate training copy and opens ilastik. Add the copy in ilastik Data Selection. ilastik is developed by the ilastik team."));
        modelStep.add(modelActions, BorderLayout.SOUTH);
        tabs.addTab("2  Model", modelStep);

        final JPanel runPane = new JPanel(new BorderLayout(8, 8));
        runPane.add(stack(text("First preview a small field and check whether cells are found correctly. Then run the selected anatomical ROIs and review every detected object."),
                labelled("Setup check", readiness),
                row(button("Check models…", "detectionGoToModels", () -> navigateStep(1)),
                    button("Edit input / ROIs…", "detectionRunEditInput", () -> openInput.run()))), BorderLayout.NORTH);
        previewAreaSummary.setName("detectionPreviewAreaSummary");
        runPane.add(stack(previewAreaSummary,
                text("Preview keeps your selected channels and depth planes. It tests the model on a small field and cannot supply full-ROI counts. Run selected ROIs always uses the complete ROI bounds.")), BorderLayout.CENTER);
        final JPanel runActions = new JPanel(new GridLayout(0, 1, 0, 3));
        runActions.add(row(button("Choose preview area…", "detectionChoosePreviewArea", this::choosePreviewArea),
                button("Reset to centre", "detectionResetPreviewArea", this::resetPreviewArea)));
        runActions.add(row(previewButton, runButton, button("Open saved prediction…", "detectionOpen", this::openPrediction)));
        runPane.add(runActions, BorderLayout.SOUTH);
        tabs.addTab("3  Preview / run", runPane);
        table.setName("detectionObjects"); table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION); table.setRowHeight(24);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        final int[] objectColumnWidths = {100, 100, 145, 280, 78, 78, 78, 105};
        for (int c = 0; c < objectColumnWidths.length; c++) table.getColumnModel().getColumn(c).setPreferredWidth(objectColumnWidths[c]);
        table.getSelectionModel().addListSelectionListener(e -> canvas.repaint());
        plane.setName("detectionReviewZ"); plane.addChangeListener(e -> canvas.refreshImage());
        addPoint.setName("detectionAddPoint");
        reviewPan.setName("detectionPan"); reviewZoom.setName("detectionZoomLabel");
        reviewZoom.setPreferredSize(new Dimension(54, reviewZoom.getPreferredSize().height));
        reviewPan.addActionListener(e -> { if (reviewPan.isSelected()) addPoint.setSelected(false); canvas.cancelGesture(); });
        addPoint.addActionListener(e -> { if (addPoint.isSelected()) reviewPan.setSelected(false); canvas.cancelGesture(); });
        final JPanel reviewPane = new JPanel(new BorderLayout(5, 5));
        reviewScope.setName("detectionReviewScope"); reviewScope.setEditable(false); reviewScope.setLineWrap(true); reviewScope.setWrapStyleWord(true); reviewScope.setOpaque(false);
        final JPanel reviewHeader = new JPanel(new BorderLayout(4, 2));
        final JPanel reviewTools = row(reviewPan,
                button("−", "detectionZoomOut", () -> canvas.zoom(.8)),
                button("Fit", "detectionFit", () -> canvas.fit()),
                button("+", "detectionZoomIn", () -> canvas.zoom(1.25)), reviewZoom,
                new JLabel("Depth plane (Z)"), plane, addPoint);
        reviewHeader.add(reviewTools, BorderLayout.NORTH);
        reviewHeader.add(reviewScope, BorderLayout.CENTER);
        reviewPane.add(reviewHeader, BorderLayout.NORTH);
        final JScrollPane objectScroll = new JScrollPane(table); objectScroll.setColumnHeaderView(table.getTableHeader());
        objectScroll.setName("detectionObjectScroll");
        objectScroll.setMinimumSize(new Dimension(360, REVIEW_OBJECTS_MIN_HEIGHT)); // header plus at least three 24 px rows
        canvas.setMinimumSize(new Dimension(300, REVIEW_CANVAS_MIN_HEIGHT));
        final JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, canvas, objectScroll);
        split.setName("detectionReviewSplit");
        split.setResizeWeight(.58);
        // Choose a useful first layout once the split has its real height. The
        // listener removes itself immediately, so user divider edits survive
        // later revalidation and unchanged-size layout passes.
        final java.awt.event.ComponentAdapter initialDivider = new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(final java.awt.event.ComponentEvent event) {
                final int height = split.getHeight();
                if (height <= 0) return;
                split.removeComponentListener(this);
                final java.awt.Insets insets = split.getInsets();
                final int divider = split.getDividerSize();
                final int available = Math.max(0, height - insets.top - insets.bottom - divider);
                final int minimumLocation = insets.top + REVIEW_CANVAS_MIN_HEIGHT;
                final int maximumLocation = height - insets.bottom - divider - REVIEW_OBJECTS_MIN_HEIGHT;
                final int proportionalLocation = insets.top + (int) Math.round(available * .58);
                split.setDividerLocation(Math.max(minimumLocation, Math.min(proportionalLocation, maximumLocation)));
            }
        };
        split.addComponentListener(initialDivider);
        reviewPane.add(split);
        final JPanel actions = new JPanel(new GridLayout(0, 1, 0, 3));
        actions.add(row(button("Accept", "detectionAccept", () -> decide(DetectionReview.Decision.ACCEPTED)),
                button("Reject", "detectionReject", () -> decide(DetectionReview.Decision.REJECTED)),
                acceptInteriorButton,
                button("Undo", "detectionUndo", this::undoReview),
                button("Redo", "detectionRedo", this::redoReview)));
        actions.add(row(button("Save corrections…", "detectionSaveReview", this::saveReview),
                button("Open corrections…", "detectionOpenReview", this::openReview),
                button("Finish review", "detectionFinish", this::finishReview)));
        categoryControls.setBorder(BorderFactory.createTitledBorder("Optional class-category proposal"));
        categories.setName("detectionCategories"); categories.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        final JScrollPane categoryScroll = new JScrollPane(categories); categoryScroll.setPreferredSize(new Dimension(300, 75));
        categoryControls.add(categoryScroll, BorderLayout.CENTER);
        categoryControls.add(row(button("Apply to unreviewed interior objects only", "detectionApplyCategories", this::applyCategories),
                button("Save category preset…", "detectionSaveCategories", this::saveCategories),
                button("Open category preset…", "detectionOpenCategories", this::openCategories)), BorderLayout.SOUTH);
        categoryToggle.setName("detectionCategoryToggle");
        categoryToggle.setEnabled(false);
        categoryToggle.addActionListener(e -> {
            final boolean expanded = categoryToggle.isSelected();
            categoryControls.setVisible(expanded);
            categoryToggle.setText(expanded ? "Hide optional category suggestions" : "Show optional category suggestions…");
            reviewPane.revalidate(); reviewPane.repaint();
        });
        categoryControls.setVisible(false);
        final JPanel reviewActions = new JPanel(new BorderLayout(4, 4));
        final JPanel reviewCategoryRow = new JPanel(new BorderLayout(8, 0));
        reviewCategoryRow.add(categoryToggle, BorderLayout.WEST); reviewCategoryRow.add(reviewStatus);
        reviewActions.add(reviewCategoryRow, BorderLayout.NORTH); reviewActions.add(actions);
        final JPanel reviewSouth = new JPanel(new BorderLayout(5, 5)); reviewSouth.add(categoryControls, BorderLayout.NORTH); reviewSouth.add(reviewActions);
        reviewPane.add(reviewSouth, BorderLayout.SOUTH); tabs.addTab("4  Review", reviewPane);

        resultSummary.setName("detectionResultSummary");
        resultsScope.setName("detectionResultsScope"); resultsScope.setEditable(false); resultsScope.setLineWrap(true); resultsScope.setWrapStyleWord(true); resultsScope.setOpaque(false);
        signalTable.setName("detectionSignalResults"); signalTable.setRowHeight(24); signalTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int c = 0; c < signalTable.getColumnModel().getColumnCount(); c++) signalTable.getColumnModel().getColumn(c).setPreferredWidth(c == 1 ? 180 : 120);
        final JPanel resultsPane = new JPanel(new BorderLayout(8, 8));
        resultsPane.add(resultSummary, BorderLayout.NORTH);
        final JPanel resultsBody = new JPanel(new BorderLayout(5, 5));
        final JPanel resultsInfo = new JPanel(new BorderLayout(4, 4));
        resultsInfo.add(resultsScope, BorderLayout.NORTH);
        signalToggle.setName("detectionSignalToggle");
        signalToggle.addActionListener(e -> {
            signalDetails.setVisible(signalToggle.isSelected());
            signalToggle.setText(signalToggle.isSelected() ? "Hide marker-area measurements" : "Show marker-area measurements…");
            resultsPane.revalidate(); resultsPane.repaint();
        });
        resultsInfo.add(signalToggle, BorderLayout.SOUTH);
        resultsBody.add(resultsInfo, BorderLayout.NORTH);
        signalDetails.setName("detectionSignalDetails"); signalDetails.setVisible(false);
        signalDetails.setBorder(BorderFactory.createTitledBorder("Marker-positive area — not cell counts"));
        signalDetails.add(text("Stained pixels are measured separately from individual objects. Physical area and volume require valid image calibration."), BorderLayout.NORTH);
        final JScrollPane signalsScroll = new JScrollPane(signalTable); signalsScroll.setColumnHeaderView(signalTable.getTableHeader());
        signalDetails.add(signalsScroll); resultsBody.add(signalDetails);
        resultsPane.add(resultsBody, BorderLayout.CENTER);
        final JPanel resultActions = new JPanel(new BorderLayout(5, 4));
        resultActions.add(exportGuidance, BorderLayout.NORTH);
        final JPanel resultButtons = new JPanel(new GridLayout(0, 2, 5, 4));
        resultButtons.add(exportCountsButton);
        resultButtons.add(button("Back to object review", "detectionBackToReview", () -> navigateStep(3)));
        resultButtons.add(button("Send review to Input", "detectionUse", this::useObjects));
        resultButtons.add(button("Open regional results", "detectionOpenResults", () -> openResults.run()));
        resultActions.add(resultButtons); resultsPane.add(resultActions, BorderLayout.SOUTH);
        tabs.addTab("5  Results / export", resultsPane);

        final JPanel batch = new JPanel(new BorderLayout(6, 6));
        batch.add(text("Add each opened section after setting its input and model. The queue is shared across section windows in this Fiji session. Runs preserve the captured ROIs; each prediction still needs review."), BorderLayout.NORTH);
        batchTable.setName("detectionBatch"); batchTable.setRowHeight(26);
        final JScrollPane batchScroll = new JScrollPane(batchTable); batchScroll.setColumnHeaderView(batchTable.getTableHeader()); batch.add(batchScroll);
        final JPanel batchActions = new JPanel(new GridLayout(0, 2, 5, 4));
        for (var action : List.of(button("Add current section", "detectionQueueAdd", this::queueCurrent),
                button("Refresh queue", "detectionQueueRefresh", this::refreshQueue),
                button("Remove selected", "detectionQueueRemove", () -> { try { if (batchTable.getSelectedRow() >= 0) DetectionBatch.SESSION.remove(batchTable.getSelectedRow()); refreshQueue(); } catch (RuntimeException e) { status.setText(e.getMessage()); } }),
                button("Run queued sections…", "detectionQueueRun", this::runQueue),
                button("Save queue…", "detectionQueueSave", () -> queueFile(true)),
                button("Open queue…", "detectionQueueOpen", () -> queueFile(false)),
                button("Retry failed/cancelled", "detectionQueueRetry", () -> {
                    try { if (batchTable.getSelectedRow() >= 0) DetectionBatch.SESSION.retry(batchTable.getSelectedRow()); refreshQueue(); }
                    catch (Exception e) { status.setText(e.getMessage()); }
                }))) batchActions.add(action);
        batch.add(batchActions, BorderLayout.SOUTH); tabs.addTab("Batch", batch);
        tabs.addChangeListener(e -> updateStepUi());
        final JPanel footer = new JPanel(new BorderLayout(6, 4)); progress.setStringPainted(true); progress.setName("detectionProgress"); progress.setString("Ready");
        footer.add(progress); footer.add(cancel, BorderLayout.EAST); footer.add(status, BorderLayout.SOUTH); add(footer, BorderLayout.SOUTH);
        for (var input : List.of(pixelModel, objectModel)) input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { reset(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { reset(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { reset(); }
            private void reset() { if (!loadingPreset) { preset = null; compatible.setSelected(false); classFiltering.setSelected(false); pendingCategoryPreset = null; updateReadiness(); } }
        });
        final javax.swing.event.DocumentListener setupChanged = new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { updateReadiness(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { updateReadiness(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { updateReadiness(); }
        };
        for (var input : List.of(executable, name, recipe)) input.getDocument().addDocumentListener(setupChanged);
        compatible.addActionListener(e -> updateReadiness());
        goal.addActionListener(e -> { updateModelGuidance(); updateReadiness(); });
        final JPanel workflowHeader = new JPanel(new BorderLayout(8, 4));
        workflowHeader.add(stepLabel, BorderLayout.WEST); workflowHeader.add(row(stepBack, stepNext), BorderLayout.EAST);
        final JPanel workflow = new JPanel(new BorderLayout(8, 8)); workflow.add(workflowHeader, BorderLayout.NORTH); workflow.add(tabs, BorderLayout.CENTER); add(workflow, BorderLayout.CENTER);
        cancel.setEnabled(false); collectControls(inputStep); collectControls(modelStep); collectControls(runPane); collectControls(actions); collectControls(reviewActions);
        collectControls(categoryControls); collectControls(resultsPane); collectControls(batchActions);
        updateModelGuidance(); updateInputSummary(); updateStepUi(); updateReadiness();
    }
    private JPanel pathRow(String label, JTextField field) {
        final JPanel row = new JPanel(new BorderLayout(6, 3)); row.add(field); row.add(button("Choose…", field.getName() + "Choose", () -> {
            final Path p = choose(false, false, null); if (p != null) { field.setText(p.toString()); preset = null; compatible.setSelected(false); }
        }), BorderLayout.EAST); return labelled(label, row);
    }
    public void setWorkflowNavigation(Runnable openInput, Runnable openResults) {
        this.openInput = Objects.requireNonNull(openInput); this.openResults = Objects.requireNonNull(openResults);
    }
    /** The workspace saves counts with the existing regional measurement service. False means the folder choice was cancelled. */
    public void setCountExporter(Function<AnalysisJob, Boolean> exporter) {
        countExporter = Objects.requireNonNull(exporter); updateExportReadiness();
    }
    public void navigateStep(int step) {
        if (step >= 0 && step < 5) tabs.setSelectedIndex(step);
    }
    private void updateStepUi() {
        final int index = tabs.getSelectedIndex();
        updateProgressVisibility();
        final List<String> labels = List.of("Input", "Model", "Preview / run", "Review", "Results / export");
        if (index >= 0 && index < labels.size()) {
            stepLabel.setText("Step " + (index + 1) + " of 5 · " + labels.get(index));
            stepBack.setEnabled(index > 0 && worker == null); stepNext.setEnabled(index < 4 && worker == null);
        } else {
            stepLabel.setText("Batch utility · guided workflow state is preserved");
            stepBack.setEnabled(worker == null); stepNext.setEnabled(false);
        }
        if (index >= 0 && index < 5) updateInputSummary();
        updateReadiness();
        if (index == 4) rebuildResults();
        if (index == 5) refreshQueue();
    }
    private void updateInputSummary() {
        try {
            final AnalysisJob job = capture.get();
            final ImageInputSummary summary = ImageInputSummary.from(job);
            final String currentModeIssue = AnalysisModeGuidance.newActionIssue(job).orElse("");
            if (!lastInputModeIssue.equals(currentModeIssue) && !lastInputModeIssue.isBlank()
                    && status.getText().contains(lastInputModeIssue)) {
                status.setText(currentModeIssue.isBlank()
                        ? "Input mode changed; the previous mode warning is clear."
                        : currentModeIssue);
            }
            lastInputModeIssue = currentModeIssue;
            final String modeIssue = currentModeIssue.isBlank() ? "Ready for a new action in this input mode." : currentModeIssue;
            inputSummary.setText("Source: " + summary.sourceTitle() + "\n"
                    + "Image: " + summary.dimensions() + "\n"
                    + "Input: " + summary.modeAndRange() + "\n"
                    + "Channel mapping: " + summary.channelMapping() + "\n"
                    + "Current scope: " + summary.roiScope() + "\n"
                    + summary.physicalScale() + "\n"
                    + summary.zSpacingEvidence() + "\n"
                    + "New action check: " + modeIssue + "\n"
                    + "Source pixels remain read-only. Model compatibility requires the same acquisition scale and channel meaning.");
            inputSummary.setToolTipText(summary.calibrationTooltip());
            inputSummary.setCaretPosition(0);
        } catch (RuntimeException error) { inputSummary.setText("Shared Analysis Input is not ready: " + error.getMessage()); }
    }
    /** Refresh the display and live mode guidance after shared Input changes elsewhere in the workspace. */
    public void refreshSharedInput() { updateInputSummary(); updateReadiness(); updateExportReadiness(); }
    private void updateModelGuidance() {
        modelGuidance.setText(goal.getSelectedItem() == Goal.CELL_COUNTS
                ? "Cell counting needs two saved models: one finds stained pixels; the other gives detected objects their own IDs. For model 2 use ilastik Object Classification from Pixel Prediction Map. Review touching cells and false detections yourself. Density Counting projects cannot provide these individual objects."
                : "Marker-positive area measures how much of each ROI contains stained pixels; it does not count cells. Only the signal model is required. If you also select a cell model, its objects are predicted too.");
    }
    /** Lightweight field checks only: do not read or hash large .ilp files while the user is typing. */
    private void updateReadiness() {
        if (loadingPreset) return;
        final List<String> missing = new ArrayList<>();
        boolean hasRegions = false;
        try {
            final AnalysisJob job = capture.get();
            AnalysisModeGuidance.newActionIssue(job).ifPresent(missing::add);
            if (!stillCurrent(job)) missing.add("Refresh the shared Input and ROIs; the section has changed.");
            hasRegions = !job.regions().isEmpty();
        } catch (RuntimeException error) { missing.add("Check Input: " + error.getMessage()); }
        if (pixelModel.getText().isBlank()) missing.add("Choose signal model 1 in Model, or open a saved preset.");
        if (goal.getSelectedItem() == Goal.CELL_COUNTS && objectModel.getText().isBlank())
            missing.add("Choose cell model 2 for individual counts. A signal model alone only measures stained area.");
        if (executable.getText().isBlank()) missing.add("Choose your installed ilastik program in Model → Advanced settings.");
        if (name.getText().isBlank()) missing.add("Name this preset in Model → Advanced settings.");
        if (recipe.getText().isBlank()) missing.add("Add training / image notes in Model (marker, image scale and training recipe).");
        if (!compatible.isSelected()) missing.add("Check that the models match this image, then tick the confirmation in Model.");
        final boolean ready = missing.isEmpty();
        readiness.setText((ready ? "Setup fields are complete. Model files, model types and input compatibility will be verified when you run."
                : "Before running:\n• " + String.join("\n• ", missing))
                + (hasRegions ? "\nFull run: anatomical ROIs are selected."
                        : "\nFor a full run, create or select a finished anatomical ROI and choose Use current ROIs in Input. A small preview can run without ROIs."));
        previewButton.setEnabled(ready && !closed && !controlsBusy);
        runButton.setEnabled(ready && hasRegions && !closed && !controlsBusy);
    }
    public void usePreset(DetectionPreset p) {
        loadingPreset = true; preset = p; name.setText(p.name()); executable.setText(p.executable()); pixelModel.setText(p.pixelModel().path());
        objectModel.setText(p.objectModel() == null ? "" : p.objectModel().path()); positiveClass.setValue(p.positiveClass());
        threshold.setValue(p.probabilityThreshold()); recipe.setText(p.acquisitionNotes()); recipe.setCaretPosition(0); classFiltering.setSelected(p.classFilteringEnabled()); threads.setValue(p.threads());
        memory.setValue(p.memoryMb()); maxInput.setValue(p.maximumInputMiB()); compatible.setSelected(true);
        goal.setSelectedItem(p.objectModel() == null ? Goal.MARKER_AREA : Goal.CELL_COUNTS); loadingPreset = false;
        updateModelGuidance(); updateReadiness();
        status.setText("Preset loaded · verify acquisition before running");
    }
    DetectionPreset settings(AnalysisJob job) throws Exception {
        for (JSpinner s : List.of(positiveClass, threshold, threads, memory, maxInput)) s.commitEdit();
        if (pixelModel.getText().isBlank()) throw new IllegalArgumentException("Choose signal model 1 (.ilp) in Model");
        if (goal.getSelectedItem() == Goal.CELL_COUNTS && objectModel.getText().isBlank())
            throw new IllegalArgumentException("Individual cell counts need cell model 2 (Object Classification from Pixel Prediction Map). A signal model alone only measures stained area.");
        if (!compatible.isSelected()) throw new IllegalArgumentException("Confirm that the model matches this acquisition and input mapping");
        // Threshold/resource/name changes preserve a loaded model's original acquisition binding.
        // Replacing a model explicitly clears the binding and asks for a new compatibility declaration.
        final DetectionPreset configured = new DetectionPreset(DetectionPreset.SCHEMA, name.getText().trim(), executable.getText().trim(),
                preset == null ? DetectionPreset.Model.capture(Path.of(pixelModel.getText().trim())) : preset.pixelModel(),
                preset != null ? preset.objectModel() : objectModel.getText().isBlank() ? null : DetectionPreset.Model.capture(Path.of(objectModel.getText().trim())),
                preset == null ? job.selection().mode() : preset.mode(),
                preset == null ? job.selection().channels() : preset.channels(),
                preset == null ? job.source().metadata().calibration() : preset.calibration(),
                preset == null ? job.source().metadata().bitDepth() : preset.bitDepth(),
                ((Number) positiveClass.getValue()).intValue(), ((Number) threshold.getValue()).doubleValue(),
                ((Number) threads.getValue()).intValue(), ((Number) memory.getValue()).intValue(), preset == null ? 3600 : preset.timeoutSeconds(),
                ((Number) maxInput.getValue()).intValue(), recipe.getText().trim(), classFiltering.isSelected());
        if (configured.classFilteringEnabled()) IlastikModelChecks.requireConfiguredTableExport(Path.of(configured.objectModel().path()));
        return configured;
    }
    private void prepareTraining() {
        if (closed || worker != null) return;
        try {
            final AnalysisJob job = capture.get();
            AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Refresh shared Input and ROIs before preparing a training copy");
            final String executablePath = executable.getText().trim();
            final Path parent = choose(true, false, null); if (parent == null) return;
            startTraining(job, parent, executablePath);
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    void startTraining(final AnalysisJob job, final Path parent, final String executablePath) {
        if (closed || worker != null) return;
        try {
            AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Refresh shared Input and ROIs before preparing a training copy");
            final long token = ++generation;
            final AtomicBoolean cancellation = new AtomicBoolean(); stop = cancellation;
            started = System.nanoTime(); stage = "Preparing exact-pixel training copy"; fraction = .05;
            busy(true); timer.start();
            final SwingWorker<DetectionTrainingHandoff.Prepared, Void> trainingWorker = new SwingWorker<>() {
                @Override protected DetectionTrainingHandoff.Prepared doInBackground() throws Exception {
                    return trainingPreparer.prepare(job, source, parent, cancellation::get);
                }
                @Override protected void done() {
                    if (worker != this) return;
                    worker = null; timer.stop();
                    if (closed || token != generation) return;
                    busy(false);
                    try {
                        final var prepared = get();
                        if (cancellation.get() || isCancelled()) {
                            stage = "Training copy cancelled";
                            status.setText("Training copy saved at " + prepared.directory() + "; ilastik was not launched.");
                        } else if (!stillCurrent(job)) {
                            stage = "Training copy saved";
                            status.setText("Training copy saved at " + prepared.directory()
                                    + "; shared input changed, so ilastik was not launched. Refresh Input before preparing another copy.");
                        } else if (closed || token != generation || cancellation.get()) {
                            stage = "Training handoff stopped";
                            status.setText("Input changed or the handoff was cancelled; ilastik was not launched.");
                        } else {
                            final long pid = trainingLauncher.launch(executablePath);
                            fraction = 1; stage = "Training copy prepared";
                            status.setText("ilastik launched (process " + pid + "). Add this image in Data Selection: "
                                    + prepared.input().toAbsolutePath());
                            status.setToolTipText("Prepared image: " + prepared.input().toAbsolutePath()
                                    + " · Training instructions: " + prepared.instructions().toAbsolutePath()
                                    + " · The image was not auto-loaded; select it in ilastik Data Selection.");
                        }
                    } catch (Exception error) {
                        stage = cancellation.get() || isCancelled() ? "Training copy cancelled" : "Training handoff stopped";
                        status.setText(rootMessage(error));
                    }
                    showProgress();
                }
            };
            worker = trainingWorker;
            trainingWorker.execute();
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void choosePreviewArea() {
        if (closed || worker != null) return;
        try {
            final var job = capture.get(); AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Refresh Analysis Input before choosing a test field.");
            final var initial = previewArea != null && samePreviewInput(job, previewAreaJob)
                    ? previewArea : DetectionService.predictionBounds(job, true, null);
            try (var picker = new PreviewAreaPanel(job, initial)) {
                final JButton use = new JButton("Use area");
                use.setEnabled(false);
                picker.addPropertyChangeListener("selectionReady", e -> use.setEnabled(picker.selectionReady()));
                final JOptionPane options = new JOptionPane(picker, JOptionPane.PLAIN_MESSAGE,
                        JOptionPane.OK_CANCEL_OPTION, null, new Object[]{use, "Cancel"}, use);
                use.addActionListener(e -> options.setValue(0));
                picker.load(source);
                final JDialog dialog = options.createDialog(this, "Choose a preview area");
                try { dialog.setVisible(true); } finally { dialog.dispose(); }
                if (Integer.valueOf(0).equals(options.getValue())) {
                    if (!stillCurrent(job) || !samePreviewInput(job, capture.get()))
                        throw new IllegalArgumentException("Input changed while selecting. Choose the preview area again.");
                    setPreviewArea(job, picker.selection());
                }
            }
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    void setPreviewArea(AnalysisJob job, SourcePixelReader.Bounds area) {
        previewArea = DetectionService.predictionBounds(job, true, area); previewAreaJob = job;
        previewAreaSummary.setText("Selected test field: " + previewArea.width() + " × " + previewArea.height()
                + " pixels at X " + previewArea.minimumX() + ", Y " + previewArea.minimumY() + ". Your anatomical ROIs are unchanged.");
    }
    private void resetPreviewArea() {
        previewArea = null; previewAreaJob = null;
        previewAreaSummary.setText("Preview uses a central field of up to 256 × 256 pixels. Choose an area to test a different part of the image.");
    }
    private static boolean samePreviewInput(AnalysisJob a, AnalysisJob b) {
        return b != null && a.source().equals(b.source()) && a.sourceContext().equals(b.sourceContext())
                && a.sectionId().equals(b.sectionId()) && a.selection().equals(b.selection())
                && a.alignmentRevision() == b.alignmentRevision() && a.roiRevision() == b.roiRevision()
                && a.regions().equals(b.regions());
    }
    SourcePixelReader.Bounds previewAreaFor(AnalysisJob job) {
        if (previewArea != null && !samePreviewInput(job, previewAreaJob))
            throw new IllegalArgumentException("Input changed. Choose a preview area again or select Reset to centre.");
        return previewArea;
    }
    private void chooseRun(boolean preview) {
        if (closed || worker != null) return;
        try {
            final var job = capture.get();
            AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!preview && job.regions().isEmpty()) throw new IllegalArgumentException("Select a finished anatomical ROI and choose Use current ROIs in Input, or use Preview field first.");
            final var p = settings(job); p.verify(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Input, selected axes, ROIs or alignment changed. Use current Input first.");
            final var area = preview ? previewAreaFor(job) : null;
            final Path folder = outputFolder == null ? choose(true, false, null) : outputFolder;
            if (folder != null) { outputFolder = folder; start(job, p, folder, preview, area); }
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    public void start(AnalysisJob job, DetectionPreset p, Path folder, boolean preview) {
        start(job, p, folder, preview, null);
    }
    private void start(AnalysisJob job, DetectionPreset p, Path folder, boolean preview, SourcePixelReader.Bounds area) {
        if (closed || worker != null) return;
        try {
            AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Input, selected axes, ROIs or alignment changed. Refresh shared Input before running.");
        } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        final long token = ++generation; stop = new AtomicBoolean(); final var cancellation = stop;
        started = System.nanoTime(); fraction = 0; stage = "Starting"; busy(true); timer.start();
        worker = new SwingWorker<DetectionService.Result, Void>() {
            @Override protected DetectionService.Result doInBackground() throws Exception {
                return new DetectionService(source).run(job, p, folder, preview, area, cancellation::get,
                        (s, f) -> SwingUtilities.invokeLater(() -> { if (!closed && token == generation) { stage = s; fraction = f; showProgress(); } }));
            }
            @Override protected void done() {
                if (worker != this) return; worker = null; timer.stop();
                if (closed || token != generation) return;
                busy(false);
                try {
                    final var done = get();
                    if (!stillCurrent(job)) { status.setText("Prediction saved for the captured input. Current input changed; open the saved result explicitly to review it."); return; }
                    install(done); stage = "Review required"; fraction = 1; status.setText(predictionStatus(done, false));
                } catch (Exception error) { stage = "Stopped"; status.setText(rootMessage(error)); }
                showProgress();
            }
        }; worker.execute();
    }
    public void install(DetectionService.Result prediction) throws Exception {
        final var job = prediction.record().job();
        if (!capture.get().source().equals(job.source())) throw new IllegalArgumentException("Prediction belongs to another source image");
        final DetectionReview nextReview = new DetectionReview(prediction, AnalysisFiles.sha256(prediction.directory().resolve("detection.json")));
        final NumericNpy.Array nextRaw = NumericNpy.read(prediction.directory().resolve("input.npy"), 512L * 1024 * 1024);
        final NumericNpy.Array nextProbabilities = NumericNpy.read(prediction.directory().resolve("probabilities.npy"), 1024L * 1024 * 1024);
        final NumericNpy.Array nextLabels = prediction.record().preset().objectModel() == null ? null
                : NumericNpy.read(prediction.directory().resolve("identities.npy"), 1024L * 1024 * 1024);
        validatePredictionArrays(prediction.record(), nextRaw, nextProbabilities, nextLabels);
        // Publish the complete new snapshot only after every file and axis has passed validation.
        result = prediction; review = nextReview; raw = nextRaw; probabilities = nextProbabilities; labels = nextLabels;
        canvas.newPrediction();
        signalToggle.setSelected(prediction.record().preset().objectModel() == null);
        signalDetails.setVisible(signalToggle.isSelected());
        signalToggle.setText(signalToggle.isSelected() ? "Hide marker-area measurements" : "Show marker-area measurements…");
        categoryToggle.setSelected(false); categoryControls.setVisible(false);
        plane.setModel(new SpinnerNumberModel(job.selection().firstSlice(), job.selection().firstSlice(), job.selection().lastSlice(), 1));
        updateCategories(); rebuild(); rebuildResults(); tabs.setSelectedIndex(3); canvas.refreshImage();
    }
    private static void validatePredictionArrays(final DetectionService.Record record, final NumericNpy.Array input,
            final NumericNpy.Array probabilities, final NumericNpy.Array identities) throws java.io.IOException {
        final var job = record.job(); final var metadata = job.source().metadata(); final var bounds = record.bounds();
        if (bounds.minimumX() < 0 || bounds.minimumY() < 0
                || (long) bounds.minimumX() + bounds.width() > metadata.width()
                || (long) bounds.minimumY() + bounds.height() > metadata.height())
            throw new java.io.IOException("Prediction crop is outside the captured source image");
        final int[] expectedInputShape = job.selection().mode() == AnalysisSelection.Mode.STACK_3D
                ? new int[]{job.selection().slices(), bounds.height(), bounds.width(), job.selection().channels().size()}
                : new int[]{bounds.height(), bounds.width(), job.selection().channels().size()};
        if (!java.util.Arrays.equals(input.shape(), expectedInputShape))
            throw new java.io.IOException("Saved input axes do not match the captured channels and source Z range");
        final String expectedInputKind = switch (metadata.bitDepth()) { case 8 -> "u1"; case 16 -> "u2"; case 32 -> "f4"; default -> "unsupported"; };
        if (!input.dtype().substring(1).equals(expectedInputKind))
            throw new java.io.IOException("Saved input pixel type does not match the captured source bit depth");
        DetectionService.validateShape(probabilities, bounds, job.selection().slices(), job.selection().mode(), false);
        final int[] probabilityShape = probabilities.shape();
        final int classes = probabilityShape[probabilityShape.length - 1];
        if (classes < 2 || classes > 32 || record.preset().positiveClass() > classes
                || !probabilities.dtype().substring(1).startsWith("f"))
            throw new java.io.IOException("Saved pixel probabilities do not match the selected class settings");
        if (identities != null) {
            DetectionService.validateShape(identities, bounds, job.selection().slices(), job.selection().mode(), true);
            if (!List.of("u1", "u2", "u4", "i4").contains(identities.dtype().substring(1)))
                throw new java.io.IOException("Saved object identities must use an integer pixel type");
        }
        if (record.instances().size() > 300_000)
            throw new java.io.IOException("Saved prediction has too many objects for interactive review");
    }
    private boolean stillCurrent(AnalysisJob job) {
        try { return current.test(job) && capture.get().selection().equals(job.selection()); } catch (RuntimeException e) { return false; }
    }
    private void decide(DetectionReview.Decision decision) { final int i = table.getSelectedRow(); if (review != null && i >= 0) edit(() -> review.decide(review.snapshot().objects().get(i).id(), decision)); }
    private void edit(Runnable action) {
        if (review == null || worker != null) return;
        try { action.run(); rebuild(); } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void acceptInterior() {
        if (review != null) edit(() -> review.acceptInterior());
    }
    private void undoReview() {
        if (review == null || worker != null) return;
        final var before = review.snapshot();
        review.undo();
        if (review.snapshot() != before) {
            rebuild(); status.setText("Last review edit undone. Check the restored decisions; class predictions remain suggestions.");
        }
    }
    private void redoReview() {
        if (review == null || worker != null) return;
        final var before = review.snapshot();
        review.redo();
        if (review.snapshot() != before) {
            rebuild(); status.setText("Last review edit restored. Check the resulting decisions; class predictions remain suggestions.");
        }
    }
    private void finishReview() {
        if (review == null || worker != null) return;
        try {
            review.finish(); rebuild(); tabs.setSelectedIndex(4);
            status.setText("Review finished. Check the reviewed-object counts and marker-area results before loading objects into regional measurements.");
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void rebuild() {
        final int selected = table.getSelectedRow(); tableModel.setRowCount(0);
        for (var o : review.snapshot().objects()) {
            final var prediction = review.classPrediction(o.id()).orElse(null);
            final String predicted = prediction == null ? "Unknown" : prediction.predictedClass();
            final String scores = prediction == null ? "" : prediction.probabilities().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .map(e -> e.getKey() + "=" + String.format(java.util.Locale.ROOT, "%.6g", e.getValue())).collect(java.util.stream.Collectors.joining("; "));
            tableModel.addRow(new Object[]{o.id(), o.decision(), predicted, scores, round(o.x()), round(o.y()), round(o.z()), o.touchesCropBoundary()});
        }
        if (selected >= 0 && selected < tableModel.getRowCount()) table.setRowSelectionInterval(selected, selected);
        final long accepted = review.snapshot().objects().stream().filter(o -> o.decision() == DetectionReview.Decision.ACCEPTED).count();
        reviewStatus.setText((result.record().previewOnly() ? "Preview · " : "") + accepted + "/" + tableModel.getRowCount()
                + " accepted · " + (review.snapshot().complete() ? "review finished" : "review required"));
        acceptInteriorButton.setEnabled(!result.record().preset().classFilteringEnabled() && worker == null);
        rebuildResults();
        canvas.repaint();
    }
    private void updateCategories() {
        categoryModel.clear();
        if (review == null) { categoryToggle.setEnabled(false); return; }
        for (String category : review.categories()) categoryModel.addElement(category);
        if (pendingCategoryPreset != null) {
            try {
                pendingCategoryPreset.verify(result.record().preset());
                if (!new java.util.HashSet<>(review.categories()).containsAll(pendingCategoryPreset.categories()))
                    throw new java.io.IOException("This category preset names classes absent from the current object table. Choose categories again; the saved preset was preserved.");
            }
            catch (Exception error) { status.setText(error.getMessage()); pendingCategoryPreset = null; }
        }
        final List<String> selected = pendingCategoryPreset == null ? List.of() : pendingCategoryPreset.categories();
        final int[] rows = java.util.stream.IntStream.range(0, categoryModel.size())
                .filter(i -> selected.contains(categoryModel.get(i))).toArray();
        if (rows.length > 0) categories.setSelectedIndices(rows); else categories.clearSelection();
        final boolean filterable = result.record().preset().classFilteringEnabled() && categoryModel.size() > 0;
        categories.setEnabled(filterable);
        categoryToggle.setEnabled(filterable && worker == null);
        categoryToggle.setToolTipText(filterable ? "Optional predicted-category suggestions; applying them changes only unreviewed interior objects." :
                "Unavailable until this prediction has a configured object class table and categories.");
        if (!filterable) {
            categoryToggle.setSelected(false); categoryToggle.setText("Category suggestions unavailable");
            categoryControls.setVisible(false);
        } else {
            categoryToggle.setText(categoryToggle.isSelected() ? "Hide optional category suggestions" : "Show optional category suggestions…");
        }
        for (Component component : categoryControls.getComponents()) {
            if (component instanceof JPanel row) for (Component child : row.getComponents()) if (child instanceof JButton button)
                button.setEnabled(filterable && worker == null);
        }
    }
    private void applyCategories() {
        if (review == null) return;
        try {
            if (pendingCategoryPreset != null) pendingCategoryPreset.verify(result.record().preset());
            final int changed = review.applyClassCategories(java.util.Set.copyOf(categories.getSelectedValuesList()));
            rebuild(); status.setText("Category proposal applied to " + changed + " unreviewed interior objects. Existing manual decisions, boundaries, and unknowns remain unchanged.");
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void saveCategories() {
        if (review == null) return;
        try {
            final var categoryPreset = DetectionCategoryPreset.forModel(result.record().preset(), categories.getSelectedValuesList());
            final Path path = choose(false, true, "detection.categories.json"); if (path == null) return;
            AnalysisFiles.save(path, "atlasalign-category-preset-envelope-v1", categoryPreset);
            pendingCategoryPreset = categoryPreset; status.setText("Category preset saved with object-model SHA-256: " + path);
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void openCategories() {
        if (review == null) return;
        try {
            final Path path = choose(false, false, null); if (path == null) return;
            final var loaded = AnalysisFiles.load(path, "atlasalign-category-preset-envelope-v1", DetectionCategoryPreset.class);
            loaded.verify(result.record().preset());
            pendingCategoryPreset = loaded; updateCategories(); status.setText("Compatible category preset loaded. Review and apply it explicitly.");
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void rebuildResults() {
        signalModel.setRowCount(0);
        if (result == null) { resultSummary.setText("No prediction loaded"); reviewScope.setText(""); reviewScope.setToolTipText(null); resultsScope.setText(""); updateExportReadiness(); return; }
        final var record = result.record();
        final String scopeText = predictionScope(record);
        reviewScope.setText(predictionReviewScope(record)); reviewScope.setToolTipText(scopeText); resultsScope.setText(scopeText);
        for (final var signal : result.record().signals()) signalModel.addRow(new Object[]{signal.roiId(), signal.name(), signal.side(),
                signal.positiveSamples(), signal.validSamples(), formatted(signal.positiveAreaMm2()), formatted(signal.positiveVolumeMm3())});
        final String historical = stillCurrent(record.job()) ? "" : "Historical same-source prediction · cannot supply current counts or regional measurements. ";
        if (review == null) { resultSummary.setText(historical + "Saved prediction · open it for object review"); updateExportReadiness(); return; }
        final long accepted = review.snapshot().objects().stream().filter(o -> o.decision() == DetectionReview.Decision.ACCEPTED).count();
        final long rejected = review.snapshot().objects().stream().filter(o -> o.decision() == DetectionReview.Decision.REJECTED).count();
        final long unresolved = review.snapshot().objects().stream().filter(o -> o.decision() == DetectionReview.Decision.UNREVIEWED).count();
        final String counts = result.record().preset().objectModel() == null
                ? "Individual cell counts: unmeasured (no object-identity model)."
                : "Reviewed objects: " + accepted + " accepted · " + rejected + " rejected · " + unresolved + " still unreviewed.";
        resultSummary.setText(historical + (record.previewOnly() ? "Preview only · " : "") + counts
                + " Marker area stays a separate pixel-class measurement · " + (review.snapshot().complete() ? "review complete" : "review required"));
        updateExportReadiness();
    }
    private static String predictionScope(final DetectionService.Record record) {
        final AnalysisJob job = record.job(); final ImageInputSummary summary = ImageInputSummary.from(job);
        final var bounds = record.bounds();
        final String crop = bounds.width() + " × " + bounds.height() + " original source pixels at X "
                + bounds.minimumX() + "–" + (bounds.minimumX() + bounds.width() - 1) + ", Y "
                + bounds.minimumY() + "–" + (bounds.minimumY() + bounds.height() - 1) + " (zero-based).";
        final String limit = record.previewOnly()
                ? "Preview field: up to 256 × 256 original pixels. All chosen channels and depth planes are included. Run selected ROIs to get regional counts; this small test field cannot export them."
                : "Full prediction field. Regional counts use exact ROI masks; context-margin objects do not enter ROI counts.";
        return "Captured input: " + summary.dimensions() + " · " + summary.modeAndRange() + "\n"
                + "Channel order: " + summary.channelMapping() + "\n"
                + "Prediction crop: " + crop + "\n" + limit;
    }
    /** Three-line review context. Full source metadata and crop detail remain available in the tooltip. */
    private static String predictionReviewScope(final DetectionService.Record record) {
        final AnalysisJob job = record.job();
        final var summary = ImageInputSummary.from(job);
        final String selectedChannels = job.selection().channels().stream()
                .map(channel -> "C" + channel.sourceChannel() + "→" + channel.marker())
                .collect(java.util.stream.Collectors.joining(" · "));
        final var bounds = record.bounds();
        final String crop = "Crop " + bounds.width() + "×" + bounds.height() + " px · X "
                + bounds.minimumX() + "–" + (bounds.maximumXExclusive() - 1) + ", Y "
                + bounds.minimumY() + "–" + (bounds.maximumYExclusive() - 1) + " (zero-based)";
        final String coverage = record.previewOnly()
                ? "PREVIEW ONLY · field ≤256×256 px · original pixels · no full-ROI counts or density"
                : "Full field · exact ROI masks define counts · context-margin objects excluded";
        return "Input " + summary.modeAndRange() + " · Channels " + selectedChannels + "\n"
                + crop + "\n" + coverage;
    }
    private static Object formatted(Double value) { return value == null ? "Unavailable" : String.format(java.util.Locale.ROOT, "%.6g", value); }
    private String countExportIssue() {
        if (result == null || review == null) return "Run selected ROIs, review the detected objects, then finish review to export cell counts.";
        if (result.record().previewOnly()) return "This is a small preview. Run selected ROIs before exporting regional cell counts.";
        if (result.record().preset().objectModel() == null) return "This is a marker-area result, without individual cell counts. Marker area is saved in marker-signal.csv in the prediction folder.";
        if (!stillCurrent(result.record().job())) return "Input, ROIs or alignment changed. Run prediction again on the current setup before exporting counts.";
        if (result.record().job().regions().isEmpty()) return "Select a finished anatomical ROI and run prediction again before exporting counts.";
        if (!review.snapshot().complete()) return "Accept or reject every object, including objects on the crop edge, then choose Finish review.";
        if (countExporter == null) return "Open this workflow from Analyze to export regional cell counts.";
        return null;
    }
    private void updateExportReadiness() {
        final String issue = countExportIssue();
        exportCountsButton.setEnabled(issue == null && !closed && !controlsBusy);
        exportGuidance.setText(issue == null
                ? "Ready to save counts, exact ROI masks and CSV tables. Counts use accepted centres inside each ROI; the accepted total above covers the whole prediction field."
                : issue);
    }
    private AnalysisJob reviewedMeasurementJob() throws Exception {
        if (review == null || result == null) throw new IllegalArgumentException("Run prediction and finish object review first");
        if (!stillCurrent(result.record().job())) throw new IllegalArgumentException("Input, ROIs or alignment changed. Re-run prediction on the current setup.");
        final var original = review.measurementJob();
        final Path correction = result.directory().resolve("review-" + java.util.UUID.randomUUID() + ".json");
        AnalysisFiles.save(correction, "atlasalign-detection-review-v1", review.snapshot());
        return new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(),
                original.sourceTitle(), original.source(), original.sourceContext(), original.alignmentRevision(), original.roiRevision(),
                original.alignmentAccepted(), original.selection(), original.regions(), original.objectsProvided(), original.objects(),
                original.objectProvenance() + "; corrections=" + correction + "; corrections_sha256=" + AnalysisFiles.sha256(correction),
                original.zSpacingEvidence(), original.planeContext());
    }
    private void exportCounts() {
        if (closed || worker != null) return;
        try {
            final String issue = countExportIssue();
            if (issue != null) throw new IllegalArgumentException(issue);
            final var job = reviewedMeasurementJob();
            if (!job.objectsProvided()) throw new IllegalArgumentException("This prediction has no individual object identities; cell counts are unmeasured.");
            final boolean started = countExporter.apply(job);
            status.setText(started ? "Saving regional cell counts in Input & measurements. The object review is kept here."
                    : "Export cancelled. Your object review is kept; choose Export reviewed cell counts when ready.");
        } catch (Exception error) { status.setText(error.getMessage()); }
        updateExportReadiness();
    }
    private void useObjects() {
        if (closed || worker != null) return;
        try {
            final var job = reviewedMeasurementJob();
            installObjects.accept(job);
            openInput.run();
            status.setText("Reviewed objects loaded into shared Input. Measure this setup before opening or exporting its regional results.");
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void savePreset() {
        try { final var p = settings(capture.get()); final Path path = choose(false, true, "analysis.preset.json");
            if (path != null) { AnalysisFiles.save(path, "atlasalign-preset-envelope-v1", p); preset = p; status.setText("Preset saved: " + path); }
        } catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void openPreset() {
        try { final Path p = choose(false, false, null); if (p != null) usePreset(AnalysisFiles.load(p, "atlasalign-preset-envelope-v1", DetectionPreset.class)); }
        catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void openPrediction() {
        final Path p = choose(true, false, null); if (p == null || worker != null) return;
        final long token = ++generation;
        // Artifact hashes are checked before a saved result is shown.
        worker = new SwingWorker<DetectionService.Result, Void>() {
            @Override protected DetectionService.Result doInBackground() throws Exception { return DetectionService.load(p); }
            @Override protected void done() {
                if (worker != this) return;
                worker = null; timer.stop();
                if (closed || token != generation) return;
                busy(false);
                try { final var saved = get(); install(saved); status.setText(predictionStatus(saved, true)); }
                catch (Exception e) { status.setText(rootMessage(e)); }
            }
        }; busy(true); cancel.setEnabled(false); worker.execute();
    }
    private void saveReview() {
        if (review == null) return;
        try { final Path p = choose(false, true, "review.detection.json"); if (p != null) { AnalysisFiles.save(p, "atlasalign-detection-review-v1", review.snapshot()); status.setText("Corrections saved separately: " + p); } }
        catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void openReview() {
        if (review == null) return;
        try { final Path p = choose(false, false, null); if (p != null) { review.restore(AnalysisFiles.load(p, "atlasalign-detection-review-v1", DetectionReview.Snapshot.class)); rebuild(); } }
        catch (Exception error) { status.setText(error.getMessage()); }
    }
    private void help() { org.atlasalign.plugin.review.WorkflowHelp.show(this, "ilastik"); }
    private void queueFile(boolean save) {
        try { final Path path = choose(false, save, save ? "sections.queue.json" : null); if (path == null) return;
            if (save) DetectionBatch.SESSION.save(path);
            else {
                if (!DetectionBatch.SESSION.entries().isEmpty() && JOptionPane.showConfirmDialog(this,"Replace this session's queue?", "Open queue", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                DetectionBatch.SESSION.restore(path);
            }
            refreshQueue(); status.setText(save ? "Queue saved" : "Queue restored. Reopen pending inputs and Add current section to reconnect; saved predictions remain reviewable.");
        } catch (Exception e) { status.setText(e.getMessage()); }
    }
    private void queueCurrent() {
        try { var job = capture.get();
            AnalysisModeGuidance.requireNewActionAllowed(job);
            var p = settings(job); p.verify(job);
            if (!stillCurrent(job)) throw new IllegalArgumentException("Use current input axes, ROIs and alignment in Input first");
            DetectionBatch.SESSION.add(job, p, source); refreshQueue(); status.setText("Captured section added. You can open the next section.");
        } catch (Exception e) { status.setText(e.getMessage()); }
    }
    private void refreshQueue() {
        batchModel.setRowCount(0);
        for (var e : DetectionBatch.SESSION.entries()) batchModel.addRow(new Object[]{e.animalId(), e.sectionId(), e.preset(), e.state(), e.output().isBlank() ? e.message() : e.output()});
    }
    private void runQueue() {
        if (worker != null || DetectionBatch.SESSION.running()) return;
        final Path folder = choose(true, false, null); if (folder == null) return;
        started = System.nanoTime(); stage = "Batch starting"; fraction = 0; stop = new AtomicBoolean(); final var cancellation = stop;
        final long token = ++generation; busy(true); timer.start();
        worker = new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                DetectionBatch.SESSION.run(folder, cancellation::get, (s, f) -> SwingUtilities.invokeLater(() -> {
                    if (!closed && token == generation) { stage = s; fraction = f; showProgress(); refreshQueue(); }
                })); return null;
            }
            @Override protected void done() {
                if (worker != this) return; worker = null; timer.stop();
                if (closed || token != generation) return;
                busy(false); refreshQueue();
                try { get(); stage = cancellation.get() ? "Batch cancelled" : "Batch finished"; status.setText("Open each saved prediction for review. Failed and queued sections are not zero counts."); }
                catch (Exception e) { stage = "Batch stopped"; status.setText(rootMessage(e)); } showProgress();
            }
        }; worker.execute();
    }
    private void showProgress() { progress.setValue((int) Math.round(100 * fraction)); progress.setString(String.format(java.util.Locale.ROOT, "%s · %d%% stages · %.1f s", stage, progress.getValue(), (System.nanoTime() - started) / 1e9)); }
    private void updateProgressVisibility() {
        // Give the image and object table the extra row during manual review.
        boolean show = controlsBusy || tabs.getSelectedIndex() != 3;
        progress.setVisible(show);
        cancel.setVisible(show);
    }
    private void busy(boolean value) {
        controlsBusy = value;
        updateProgressVisibility();
        controls.forEach(c -> c.setEnabled(!value)); cancel.setEnabled(value);
        updateReadiness(); updateExportReadiness();
        final int index = tabs.getSelectedIndex(); stepBack.setEnabled(!value && (index > 0 || index == 5)); stepNext.setEnabled(!value && index >= 0 && index < 4);
    }
    private void collectControls(Container container) { for (Component c : container.getComponents()) { if (c instanceof AbstractButton || c instanceof JTextField || c instanceof JSpinner || c instanceof JTextArea || c instanceof JList<?> || c instanceof JComboBox<?>) controls.add((JComponent)c); if (c instanceof Container child) collectControls(child); } }
    public void cancel() { if (stop != null) stop.set(true); }
    @Override public void close() { closed = true; generation++; cancel(); timer.stop(); canvas.closeDisplay(); }
    public boolean busy() { return worker != null; }
    private Path choose(boolean folder, boolean save, String filename) {
        final var chooser = new JFileChooser(); chooser.setFileSelectionMode(folder ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
        if (filename != null) chooser.setSelectedFile(new java.io.File(filename));
        if ((save ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this)) != JFileChooser.APPROVE_OPTION) return null;
        final Path p = chooser.getSelectedFile().toPath();
        if (save && Files.exists(p) && JOptionPane.showConfirmDialog(this, "Replace this saved record?", "Existing file", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return null;
        return p;
    }
    private static String discoverExecutable() {
        final String path = "/Applications/ilastik-1.4.2-arm64-OSX.app/Contents/MacOS/ilastik";
        return Files.isExecutable(Path.of(path)) ? path : "";
    }
    private static JTextField field(String value, String name) { var f = new JTextField(value, 28); f.setName(name); return f; }
    private static JButton button(String text, String name, Runnable run) { var b = new JButton(text); b.setName(name); b.addActionListener(e -> run.run()); return b; }
    private static JPanel row(Component... children) { var p = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 3)); for (var c : children) p.add(c); return p; }
    private static JPanel labelled(String label, Component child) { var p = new JPanel(new BorderLayout(0, 3)); p.add(new JLabel(label), BorderLayout.NORTH); p.add(child); return p; }
    private static JPanel stack(JComponent... children) {
        final JPanel panel = new ModelForm(); final var g = new GridBagConstraints();
        g.gridx = 0; g.gridy = 0; g.anchor = GridBagConstraints.NORTHWEST; g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1; g.insets = new Insets(4, 2, 4, 2);
        for (final var child : children) { panel.add(child, g); g.gridy++; }
        g.weighty = 1; panel.add(Box.createVerticalGlue(), g);
        return panel;
    }
    private static JTextArea text(String text) { var a = new JTextArea(text, 0, 48); a.setLineWrap(true); a.setWrapStyleWord(true); a.setEditable(false); a.setOpaque(false); return a; }
    private static String rootMessage(Throwable error) { while (error.getCause() != null) error = error.getCause(); return error.getMessage(); }
    private String predictionStatus(DetectionService.Result prediction, boolean reopened) {
        if (reopened && !stillCurrent(prediction.record().job()))
            return "Historical same-source prediction reopened for review only. It cannot supply current counts or regional measurements.";
        final String message = reopened ? "Saved prediction reopened; open its corrections separately."
                : "Prediction saved: " + prediction.directory();
        final var classTableWarning = prediction.record().warnings().stream()
                .filter(warning -> warning.startsWith("Object class table rejected:"))
                .findFirst();
        return classTableWarning.map(warning -> (reopened
                ? "Saved prediction reopened for manual review only. "
                : "Prediction saved for manual review only. ") + warning).orElse(message);
    }
    private static String round(double d) { return String.format(java.util.Locale.ROOT, "%.1f", d); }

    private static final class ModelForm extends JPanel implements Scrollable {
        ModelForm() { super(new GridBagLayout()); }
        public Dimension getPreferredScrollableViewportSize() { return new Dimension(780, 590); }
        public int getScrollableUnitIncrement(Rectangle r, int orientation, int direction) { return 24; }
        public int getScrollableBlockIncrement(Rectangle r, int orientation, int direction) { return Math.max(24, r.height - 30); }
        public boolean getScrollableTracksViewportWidth() { return true; }
        public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private final class PredictionCanvas extends JPanel {
        private final AnalysisViewport view = new AnalysisViewport();
        private BufferedImage image;
        private SourcePixelReader.Bounds imageBounds;
        private long renderGeneration;
        private SwingWorker<BufferedImage, Void> renderer;
        private final Timer renderTimer = new Timer(50, e -> refreshImage());
        private String dragging;
        private double dragX, dragY, pressX, pressY, startX, startY, startZ;
        private boolean moved, panning, spaceDown;
        private int panX, panY, renderedPlane = -1;
        PredictionCanvas() {
            setName("detectionCanvas"); setBackground(new Color(21, 25, 31)); setPreferredSize(new Dimension(680, 340));
            setFocusable(true); renderTimer.setRepeats(false);
            setToolTipText("Scroll to zoom. Pan or hold Space to move the view. Turn Pan off to drag cell centres.");
            final var mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (review == null || worker != null || closed) return;
                    requestFocusInWindow(); updateViewSize();
                    panning = reviewPan.isSelected() || spaceDown || SwingUtilities.isMiddleMouseButton(e);
                    panX = e.getX(); panY = e.getY();
                    if (panning || !SwingUtilities.isLeftMouseButton(e) || !view.contains(e.getX(), e.getY())) return;
                    final var p = sourcePoint(e);
                    if (addPoint.isSelected()) { edit(() -> review.add(p[0], p[1], (Integer) plane.getValue() - 1)); return; }
                    final var list = review.snapshot().objects(); int selected = -1; double nearest = 12 / scale();
                    for (int i = 0; i < list.size(); i++) { var o = list.get(i);
                        if (Math.abs(o.z() - ((Integer) plane.getValue() - 1)) > .51) continue;
                        final double d = Math.hypot(o.x() - p[0], o.y() - p[1]); if (d < nearest) { nearest = d; selected = i; }
                    }
                    if (selected >= 0) { table.setRowSelectionInterval(selected, selected); dragging = list.get(selected).id(); pressX = p[0]; pressY = p[1]; startX = dragX = list.get(selected).x(); startY = dragY = list.get(selected).y(); startZ = list.get(selected).z(); moved = false; }
                }
                @Override public void mouseDragged(MouseEvent e) {
                    if (panning) {
                        view.pan(e.getX() - panX, e.getY() - panY); panX = e.getX(); panY = e.getY(); viewChanged();
                    } else if (dragging != null) {
                        var p = sourcePoint(e); dragX = startX + p[0] - pressX; dragY = startY + p[1] - pressY; moved = true; repaint();
                    }
                }
                @Override public void mouseReleased(MouseEvent e) {
                    if (panning) { panning = false; return; }
                    if (dragging == null) return; final String id = dragging; dragging = null;
                    // Display zoom and XY edits must retain the original fractional depth.
                    if (moved) edit(() -> review.move(id, dragX, dragY, startZ)); repaint();
                }
                @Override public void mouseWheelMoved(MouseWheelEvent e) {
                    if (result == null || dragging != null || panning) return;
                    updateViewSize(); view.zoom(Math.pow(1.2, -e.getPreciseWheelRotation()), e.getX(), e.getY()); viewChanged();
                }
            }; addMouseListener(mouse); addMouseMotionListener(mouse); addMouseWheelListener(mouse);
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("pressed SPACE"), "panStart");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("released SPACE"), "panEnd");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ESCAPE"), "cancelDrag");
            getActionMap().put("panStart", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { if (dragging == null) spaceDown = true; } });
            getActionMap().put("panEnd", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { spaceDown = false; } });
            getActionMap().put("cancelDrag", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { cancelGesture(); } });
            addFocusListener(new FocusAdapter() { @Override public void focusLost(FocusEvent e) { spaceDown = false; } });
            addComponentListener(new ComponentAdapter() { @Override public void componentResized(ComponentEvent e) { cancelGesture(); viewChanged(); } });
        }
        void cancelGesture() { dragging = null; panning = moved = false; repaint(); }
        void newPrediction() {
            cancelGesture(); image = null; imageBounds = null; renderedPlane = -1;
            view.bounds(result.record().bounds()); updateViewSize();
        }
        void updateViewSize() { view.size(getWidth(), getHeight()); }
        void fit() { cancelGesture(); view.fit(); viewChanged(); }
        void zoom(double factor) {
            if (result == null || dragging != null || panning) return;
            updateViewSize(); view.zoom(factor, getWidth() / 2.0, getHeight() / 2.0); viewChanged();
        }
        private void viewChanged() {
            updateViewSize(); reviewZoom.setText(String.format(java.util.Locale.ROOT, "%.0f%%", view.scale() * 100));
            if (!closed && result != null) renderTimer.restart(); repaint();
        }
        void closeDisplay() { renderGeneration++; renderTimer.stop(); if (renderer != null) renderer.cancel(true); cancelGesture(); }
        void refreshImage() {
            if (closed || raw == null || result == null) return;
            renderTimer.stop(); updateViewSize();
            final long token = ++renderGeneration; final var record = result.record();
            if (renderer != null) renderer.cancel(true);
            final NumericNpy.Array input = raw, ids = labels, probs = probabilities;
            final int z = (Integer) plane.getValue() - record.job().selection().firstSlice();
            if (z != renderedPlane) { image = null; cancelGesture(); }
            renderedPlane = z;
            final var visible = view.visible(); final double shownScale = view.scale();
            renderer = new SwingWorker<>() {
                @Override protected BufferedImage doInBackground() {
                    return DetectionDisplay.render(input, ids, probs, record, z, visible, shownScale, this::isCancelled);
                }
                @Override protected void done() {
                    if (closed || token != renderGeneration || isCancelled()) return;
                    try { image = get(); imageBounds = visible; repaint(); }
                    catch (Exception e) { status.setText(rootMessage(e)); }
                }
            }; renderer.execute();
            reviewZoom.setText(String.format(java.util.Locale.ROOT, "%.0f%%", shownScale * 100));
        }
        double scale() { updateViewSize(); return view.scale(); }
        double[] sourcePoint(MouseEvent e) { updateViewSize(); return new double[]{view.sourceX(e.getX()), view.sourceY(e.getY())}; }
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics); updateViewSize();
            final Graphics2D g = (Graphics2D) graphics.create(); g.setColor(Color.WHITE);
            String channelLabel = "No prediction loaded";
            if (result != null) {
                final var job = result.record().job(); final var selected = job.selection().channels().get(0);
                final String sourceLabel = job.source().metadata().channelLabels().get(selected.sourceChannel() - 1);
                channelLabel = "Raw C" + selected.sourceChannel()
                        + (sourceLabel == null || sourceLabel.isBlank() ? "" : " [" + sourceLabel + "]") + " → " + selected.marker();
            }
            g.drawString(channelLabel + " · scroll to zoom · Pan moves the view", 12, 17);
            if (result == null) { g.dispose(); return; }
            g.clip(view.area());
            if (image != null && imageBounds != null) {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                final var transform = new java.awt.geom.AffineTransform();
                transform.translate(view.screenX(imageBounds.minimumX() - .5), view.screenY(imageBounds.minimumY() - .5));
                transform.scale(imageBounds.width() * view.scale() / image.getWidth(), imageBounds.height() * view.scale() / image.getHeight());
                g.drawImage(image, transform, null);
            }
            int selected = table.getSelectedRow(), i = 0;
            for (var o : review.snapshot().objects()) {
                if (Math.abs(o.z() - ((Integer) plane.getValue() - 1)) <= .51) {
                    g.setColor(o.decision() == DetectionReview.Decision.REJECTED ? Color.RED : o.decision() == DetectionReview.Decision.ACCEPTED ? Color.GREEN : Color.ORANGE);
                    int x = (int) Math.round(view.screenX(o.x())), y = (int) Math.round(view.screenY(o.y()));
                    g.drawOval(x - 4, y - 4, 8, 8); if (i == selected) { g.drawOval(x - 7, y - 7, 14, 14); g.drawString(o.id(), x + 8, y); }
                } i++;
            }
            if (dragging != null) { g.setColor(Color.YELLOW); g.drawOval((int) Math.round(view.screenX(dragX)) - 5, (int) Math.round(view.screenY(dragY)) - 5, 10, 10); }
            g.dispose();
        }
    }
}
