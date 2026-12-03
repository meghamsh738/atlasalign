package org.atlasalign.plugin.analysis;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.table.DefaultTableModel;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.export.SourcePixelReader;

/** Saved, editable regional-count proposal and per-side cell review. */
public final class RegionalCountReviewPanel extends JPanel implements AutoCloseable {
    enum CloseChoice { SAVE, DISCARD, KEEP_EDITING }

    @FunctionalInterface
    interface ClosePrompt {
        CloseChoice choose(java.awt.Component owner);
    }

    private record ReviewState(String runId, DetectionReview review,
            DetectionReview.Snapshot savedSnapshot) { }
    private record CountRow(String regionId, String side, long pixels,
            Long proposed, Long accepted, Double area, Double density) { }

    @FunctionalInterface
    private interface BackgroundTask<T> {
        T run(BooleanSupplier cancelled, Consumer<String> progress) throws Exception;
    }

    private final RegionalCountJob job;
    private final SourcePixelReader source;
    private final Path directory;
    private final BooleanSupplier isCurrent;
    private final Runnable onClose;
    private final ClosePrompt closePrompt;
    private JFrame window;
    private final JLabel freshness = new JLabel("Checking section alignment…");
    private final JLabel support = new JLabel();
    private final JLabel status = new JLabel("Opening saved count review…");
    private final JLabel reviewSummary = new JLabel(" ");
    private final JTextArea countSummary = new JTextArea("Exact HIP masks · original source pixels");
    private final JButton applyOutline = new JButton("Save outline edits");
    private final JButton discardOutline = new JButton("Discard outline draft");
    private final JButton runDetection = new JButton("Run Iba1 detection");
    private final JButton saveReview = new JButton("Save object review");
    private final JButton finishReview = new JButton("Finish review");
    private final JButton export = new JButton("Export reviewed counts…");
    private final JButton cancel = new JButton("Cancel current task");
    private final JButton accept = new JButton("Accept selected");
    private final JButton reject = new JButton("Reject selected");
    private final JButton showAllDots = new JButton("Show all dots");
    private final JButton undo = new JButton("Undo");
    private final JButton redo = new JButton("Redo");
    private final JToggleButton selectTool = new JToggleButton("Select / move cells");
    private final JToggleButton addTool = new JToggleButton("Add cell centre");
    private final JToggleButton outlineTool = new JToggleButton("Edit HIP outline");
    private final JToggleButton panTool = new JToggleButton("Pan");
    private final JSpinner minimumFootprint = new JSpinner(
            new SpinnerNumberModel(1L, 1L, Long.MAX_VALUE, 1L));
    private final DefaultTableModel objectModel = new DefaultTableModel(
            new Object[]{"Object", "Footprint samples", "Decision", "X", "Y", "Z", "Manual", "Crop edge"}, 0) {
        @Override public boolean isCellEditable(final int row, final int column) { return false; }
    };
    private final DefaultTableModel countModel = new DefaultTableModel(
            new Object[]{"Visible side", "ROI pixels", "Proposed", "Accepted so far", "Area / volume", "Reviewed density"}, 0) {
        @Override public boolean isCellEditable(final int row, final int column) { return false; }
    };
    private final JTable objects = new JTable(objectModel);
    private final JTable counts = new JTable(countModel);
    private final JTextArea scope = new JTextArea(3, 50);
    private final RegionalCountReviewCanvas canvas;
    private final Timer freshnessTimer;

    private List<AnalysisRoi> outlineDraft;
    private long appliedRoiRevision;
    private String runId;
    private DetectionReview review;
    private DetectionReview.Snapshot savedReviewSnapshot;
    private boolean current;
    private boolean closed;
    private boolean closing;
    private boolean releaseScheduled;
    private boolean closePromptWhenIdle;
    private boolean saveForClose;
    private boolean taskStarting;
    private SwingWorker<?, ?> worker;
    private AtomicBoolean taskCancellation;
    private SwingWorker<List<CountRow>, Void> countWorker;
    private AtomicBoolean countCancellation;
    private long countGeneration;

    /** Opens the review on Swing's event thread and owns reader release through {@code onClose}. */
    public static void open(final RegionalCountJob job,
            final SourcePixelReader source, final Path directory,
            final BooleanSupplier isCurrent, final Runnable onClose) {
        Objects.requireNonNull(job, "job");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(isCurrent, "isCurrent");
        Objects.requireNonNull(onClose, "onClose");
        SwingUtilities.invokeLater(() -> {
            final RegionalCountReviewPanel panel = new RegionalCountReviewPanel(
                    job, source, directory, isCurrent, onClose);
            panel.showWindow();
        });
    }

    private RegionalCountReviewPanel(final RegionalCountJob job,
            final SourcePixelReader source, final Path directory,
            final BooleanSupplier isCurrent, final Runnable onClose) {
        this(job, source, directory, isCurrent, onClose,
                RegionalCountReviewPanel::showClosePrompt);
    }

    RegionalCountReviewPanel(final RegionalCountJob job,
            final SourcePixelReader source, final Path directory,
            final BooleanSupplier isCurrent, final Runnable onClose,
            final ClosePrompt closePrompt) {
        super(new BorderLayout(8, 8));
        this.job = job;
        this.source = source;
        this.directory = directory.toAbsolutePath();
        this.isCurrent = isCurrent;
        this.onClose = onClose;
        this.closePrompt = Objects.requireNonNull(closePrompt, "closePrompt");
        final AnalysisJob saved = job.analysisJob();
        outlineDraft = saved.regions();
        appliedRoiRevision = saved.roiRevision();
        runId = job.currentRunId().orElse(null);
        canvas = new RegionalCountReviewCanvas(source,
                new RegionalCountReviewCanvas.Listener() {
                    @Override public void reviewChanged() { reviewChangedFromCanvas(); }
                    @Override public void outlineChanged(final List<AnalysisRoi> regions) {
                        outlineDraft = List.copyOf(regions);
                        scheduleCounts();
                        refreshControls();
                    }
                    @Override public void selectedCellChanged(final String id) {
                        selectObjectRow(id);
                    }
                    @Override public void problem(final String message) {
                        if (message != null && !message.isBlank()) status.setText(message);
                    }
                }, saved, outlineDraft, null);
        buildInterface(saved);
        current = checkCurrent();
        support.setText(job.supportIndicator());
        support.setToolTipText(String.join("; ", job.provenance().scaleReasons()));
        freshnessTimer = new Timer(700, event -> refreshControls());
    }

    private void showWindow() {
        final JFrame window = ensureWindow();
        window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(final WindowEvent event) { requestClose(); }
        });
        window.setContentPane(this);
        window.setMinimumSize(new Dimension(930, 620));
        window.setSize(1180, 800);
        window.setLocationRelativeTo(null);
        window.setVisible(true);
        freshnessTimer.start();
        if (!source.snapshot().equals(job.analysisJob().source())) {
            status.setText("The opened source no longer matches this saved count proposal. Close and prepare the section again.");
            refreshControls();
            return;
        }
        scheduleCounts();
        if (runId == null) {
            status.setText("Outline ready. Run Iba1 detection to review individual cell centres.");
            refreshControls();
        } else {
            loadCurrentReview();
        }
    }

    private void buildInterface(final AnalysisJob saved) {
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        setPreferredSize(new Dimension(1180, 800));

        final JLabel title = new JLabel("HIP regional count review · " + saved.sectionId());
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, 19f));
        scope.setName("regionalCountReviewScope");
        scope.setEditable(false);
        scope.setLineWrap(true);
        scope.setWrapStyleWord(true);
        scope.setOpaque(false);
        scope.setText("Captured section " + saved.sectionId() + " · "
                + saved.selection().mode() + " · C"
                + saved.selection().channels().stream()
                        .map(channel -> Integer.toString(channel.sourceChannel()))
                        .collect(java.util.stream.Collectors.joining(", C"))
                + " · Z " + saved.selection().firstSlice()
                + (saved.selection().lastSlice() == saved.selection().firstSlice()
                        ? "" : "–" + saved.selection().lastSlice())
                + ". Counts use object centres inside each exact HIP mask.");
        final JPanel heading = new JPanel(new BorderLayout(8, 3));
        final JPanel headingTop = new JPanel(new BorderLayout(8, 3));
        headingTop.add(title, BorderLayout.WEST);
        headingTop.add(support, BorderLayout.EAST);
        heading.add(headingTop, BorderLayout.NORTH);
        heading.add(scope, BorderLayout.CENTER);
        heading.add(freshness, BorderLayout.SOUTH);
        add(heading, BorderLayout.NORTH);

        final JPanel tools = new JPanel(new BorderLayout(5, 5));
        final ButtonGroup toolGroup = new ButtonGroup();
        for (final JToggleButton button : List.of(selectTool, addTool, outlineTool, panTool)) {
            toolGroup.add(button);
            button.setFocusable(false);
        }
        selectTool.setName("regionalCountSelectTool");
        addTool.setName("regionalCountAddCellTool");
        outlineTool.setName("regionalCountOutlineTool");
        panTool.setName("regionalCountPanTool");
        selectTool.setSelected(true);
        selectTool.addActionListener(event -> canvas.setTool(RegionalCountReviewCanvas.Tool.SELECT));
        addTool.addActionListener(event -> canvas.setTool(RegionalCountReviewCanvas.Tool.ADD_CELL));
        outlineTool.addActionListener(event -> canvas.setTool(RegionalCountReviewCanvas.Tool.EDIT_OUTLINE));
        panTool.addActionListener(event -> canvas.setTool(RegionalCountReviewCanvas.Tool.PAN));
        minimumFootprint.setName("regionalCountMinimumFootprint");
        minimumFootprint.setToolTipText("Display-only minimum from the original ilastik instance.samples value. Set to 1 to show every automated dot.");
        minimumFootprint.setPreferredSize(new Dimension(92,
                minimumFootprint.getPreferredSize().height));
        minimumFootprint.addChangeListener(event -> updateDisplayFilter());
        showAllDots.setName("regionalCountShowAllDots");
        showAllDots.setToolTipText("Reset the display filter to one native sample so every automated dot is visible.");
        showAllDots.addActionListener(event -> minimumFootprint.setValue(1L));
        final JButton fit = new JButton("Fit image");
        fit.setName("regionalCountFitImage");
        fit.addActionListener(event -> canvas.fit());
        final JPanel toolButtons = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        toolButtons.add(selectTool);
        toolButtons.add(addTool);
        toolButtons.add(outlineTool);
        toolButtons.add(panTool);
        toolButtons.add(fit);
        final JPanel filterControls = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        filterControls.add(new JLabel("Minimum footprint (native samples)"));
        filterControls.add(minimumFootprint);
        filterControls.add(showAllDots);
        final JPanel toolbarRows = new JPanel(new GridLayout(0, 1, 0, 3));
        toolbarRows.add(toolButtons);
        toolbarRows.add(filterControls);
        final JLabel instructions = new JLabel("Outline: drag a vertex; double-click an edge to add one; select a vertex and press Delete to remove it. Scroll to zoom; hold Space to pan.");
        tools.add(toolbarRows, BorderLayout.NORTH);
        tools.add(instructions, BorderLayout.SOUTH);

        canvas.setMinimumSize(new Dimension(420, 400));
        final JPanel objectPane = objectPane();
        final JPanel countPane = countPane();
        final JTabbedPane rightTabs = new JTabbedPane();
        rightTabs.addTab("Objects", objectPane);
        rightTabs.addTab("Per-side counts", countPane);
        final JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                canvas, rightTabs);
        split.setResizeWeight(.67);
        split.setDividerLocation(760);
        final JPanel center = new JPanel(new BorderLayout(6, 6));
        center.add(tools, BorderLayout.NORTH);
        center.add(split);
        add(center, BorderLayout.CENTER);

        applyOutline.setName("regionalCountApplyOutline");
        discardOutline.setName("regionalCountDiscardOutline");
        runDetection.setName("regionalCountRunDetection");
        saveReview.setName("regionalCountSaveReview");
        finishReview.setName("regionalCountFinishReview");
        export.setName("regionalCountExport");
        cancel.setName("regionalCountCancel");
        applyOutline.addActionListener(event -> applyOutlineDraft());
        discardOutline.addActionListener(event -> discardOutlineDraft());
        runDetection.addActionListener(event -> runDetection());
        saveReview.addActionListener(event -> saveReview());
        finishReview.addActionListener(event -> finishReview());
        export.addActionListener(event -> chooseExportFolder());
        cancel.addActionListener(event -> cancelTask());
        final JPanel edits = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        edits.add(applyOutline);
        edits.add(discardOutline);
        edits.add(runDetection);
        edits.add(saveReview);
        edits.add(finishReview);
        edits.add(export);
        edits.add(cancel);
        final JPanel footer = new JPanel(new BorderLayout(5, 5));
        footer.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        footer.add(reviewSummary, BorderLayout.NORTH);
        footer.add(status, BorderLayout.CENTER);
        footer.add(edits, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        cancel.setEnabled(false);
    }

    private JPanel objectPane() {
        objects.setName("regionalCountObjects");
        objects.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        objects.setRowHeight(24);
        objects.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                final int row = objects.getSelectedRow();
                if (row >= 0 && row < objectModel.getRowCount()) {
                    canvas.selectCell(String.valueOf(objectModel.getValueAt(row, 0)));
                }
            }
        });
        final JScrollPane scroll = new JScrollPane(objects);
        final JPanel actions = new JPanel(new GridLayout(0, 2, 5, 5));
        accept.setName("regionalCountAcceptCell");
        reject.setName("regionalCountRejectCell");
        undo.setName("regionalCountUndo");
        redo.setName("regionalCountRedo");
        accept.addActionListener(event -> decideSelected(DetectionReview.Decision.ACCEPTED));
        reject.addActionListener(event -> decideSelected(DetectionReview.Decision.REJECTED));
        undo.addActionListener(event -> changeReview(() -> review.undo()));
        redo.addActionListener(event -> changeReview(() -> review.redo()));
        actions.add(accept);
        actions.add(reject);
        actions.add(undo);
        actions.add(redo);
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JPanel guide = new JPanel(new GridLayout(0, 1, 0, 2));
        guide.add(new JLabel("Green = accepted · red = rejected · cyan = needs a decision"));
        guide.add(new JLabel("Footprint filtering only hides dots; proposals, decisions, counts and exports are unchanged."));
        guide.add(new JLabel("Set the minimum to 1 or choose Show all dots to inspect every prediction."));
        panel.add(guide, BorderLayout.NORTH);
        panel.add(scroll);
        panel.add(actions, BorderLayout.SOUTH);
        return panel;
    }

    private JPanel countPane() {
        counts.setName("regionalCountPerSide");
        counts.setRowHeight(25);
        final boolean stack = job.analysisJob().selection().mode() == AnalysisSelection.Mode.STACK_3D;
        countModel.setColumnIdentifiers(new Object[]{"Visible side",
                stack ? "ROI voxels" : "ROI pixels", "Proposed", "Accepted so far",
                stack ? "Volume (mm³)" : "Area (mm²)",
                stack ? "Reviewed / mm³" : "Reviewed / mm²"});
        final int[] widths = {115, 80, 75, 100, 95, 110};
        for (int column = 0; column < widths.length; column++) {
            counts.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        countSummary.setName("regionalCountSummary");
        countSummary.setEditable(false);
        countSummary.setLineWrap(true);
        countSummary.setWrapStyleWord(true);
        countSummary.setOpaque(false);
        countSummary.setFocusable(false);
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.add(countSummary, BorderLayout.NORTH);
        panel.add(new JScrollPane(counts), BorderLayout.CENTER);
        final JTextArea note = new JTextArea("Each row uses that visible image-side HIP mask only. Accepted cell centres are counted once per side. Density is shown only when physical calibration is supported; uncertain scale leaves the count and pixel denominator visible.");
        note.setEditable(false);
        note.setLineWrap(true);
        note.setWrapStyleWord(true);
        note.setOpaque(false);
        panel.add(note, BorderLayout.SOUTH);
        return panel;
    }

    private void loadCurrentReview() {
        final String selectedRun = runId;
        startTask("Opening saved object review…", (cancelled, progress) -> {
            if (cancelled.getAsBoolean()) throw new CancellationException("Review opening cancelled");
            if (selectedRun == null || !job.currentRunId().filter(selectedRun::equals).isPresent()) {
                throw new IOException("The saved prediction no longer matches the current HIP outline. Run detection again.");
            }
            final DetectionReview loaded = job.openReview(selectedRun);
            return new ReviewState(selectedRun, loaded, loaded.snapshot());
        }, loaded -> {
            runId = loaded.runId();
            review = loaded.review();
            savedReviewSnapshot = loaded.savedSnapshot();
            canvas.setData(job.analysisJob(), outlineDraft, review, true);
            rebuildObjects();
            scheduleCounts();
            status.setText("Saved prediction opened. Review each detected object, save your corrections, then export counts.");
        });
    }

    private void applyOutlineDraft() {
        applyOutlineDraft(null, null);
    }

    private void applyOutlineDraft(final Runnable afterSave,
            final Consumer<Throwable> failed) {
        if (!ensureCurrent("save outline edits")) {
            if (failed != null) failed.accept(new IllegalStateException(status.getText()));
            return;
        }
        if (!outlineDirty()) {
            runAfterSave(afterSave);
            return;
        }
        final long expectedRevision = appliedRoiRevision;
        final List<AnalysisRoi> nextDraft = List.copyOf(outlineDraft);
        startTask("Saving HIP outline edits…", (cancelled, progress) -> {
            if (cancelled.getAsBoolean()) throw new CancellationException("Outline save cancelled");
            final AnalysisJob latest = job.analysisJob();
            if (latest.roiRevision() != expectedRevision
                    && latest.regions().equals(nextDraft)) {
                // replaceOutlines installs the validated candidate before the
                // atomic sidecar write. If that write failed, retry saving the
                // same in-memory draft instead of losing it to a revision error.
                job.save(directory);
            } else {
                job.replaceOutlines(expectedRevision, nextDraft);
            }
            return job.analysisJob();
        }, saved -> {
            outlineDraft = saved.regions();
            appliedRoiRevision = saved.roiRevision();
            runId = null;
            review = null;
            savedReviewSnapshot = null;
            canvas.setData(saved, outlineDraft, null, false);
            rebuildObjects();
            scheduleCounts();
            status.setText("HIP outline saved. The old prediction is now out of date; run detection again before reviewing counts.");
            runAfterSave(afterSave);
        }, failed);
    }

    private void discardOutlineDraft() {
        if (!ensureCurrent("discard the outline draft")) return;
        final List<AnalysisRoi> persisted = job.analysisJob().regions();
        outlineDraft = persisted;
        appliedRoiRevision = job.analysisJob().roiRevision();
        canvas.setData(job.analysisJob(), outlineDraft, review, false);
        scheduleCounts();
        status.setText("Unapplied outline edits discarded.");
        refreshControls();
    }

    private void runDetection() {
        if (!ensureCurrent("run Iba1 detection")) return;
        if (outlineDirty()) {
            status.setText("Save or discard the HIP outline draft before running detection.");
            return;
        }
        startTask("Running Iba1 detection…", (cancelled, progress) -> {
            job.runDetection(directory, cancelled,
                    (label, fraction) -> progress.accept(label));
            if (cancelled.getAsBoolean()) throw new CancellationException("Detection cancelled");
            final String nextRun = job.currentRunId().orElseThrow(() ->
                    new IOException("Detection finished without a current saved prediction."));
            final DetectionReview opened = job.openReview(nextRun);
            return new ReviewState(nextRun, opened, opened.snapshot());
        }, loaded -> {
            runId = loaded.runId();
            review = loaded.review();
            savedReviewSnapshot = loaded.savedSnapshot();
            canvas.setData(job.analysisJob(), outlineDraft, review, true);
            rebuildObjects();
            scheduleCounts();
            status.setText("Prediction saved. Review each detected object before exporting cell counts.");
        });
    }

    private void saveReview() {
        saveReview(null, null);
    }

    private void saveReview(final Runnable afterSave,
            final Consumer<Throwable> failed) {
        if (!ensureCurrent("save object decisions")) {
            if (failed != null) failed.accept(new IllegalStateException(status.getText()));
            return;
        }
        if (review == null || runId == null) {
            if (failed != null) failed.accept(new IllegalStateException(
                    "There is no saved prediction to attach these object decisions to."));
            return;
        }
        final String selectedRun = runId;
        final DetectionReview selectedReview = review;
        startTask("Saving object review…", (cancelled, progress) -> {
            if (cancelled.getAsBoolean()) throw new CancellationException("Object review save cancelled");
            job.saveReview(selectedRun, selectedReview);
            return selectedReview.snapshot();
        }, saved -> {
            savedReviewSnapshot = saved;
            status.setText("Object decisions saved with their prediction identity.");
            refreshControls();
            runAfterSave(afterSave);
        }, failed);
    }

    private void finishReview() {
        if (!ensureCurrent("finish object review")) return;
        if (review == null) return;
        try {
            review.finish();
            rebuildObjects();
            scheduleCounts();
            status.setText("Every object has a decision. Save the review before exporting counts.");
            refreshControls();
        } catch (RuntimeException error) {
            final String detail = message(error);
            status.setText(minimumFootprint() > 1
                    && detail.toLowerCase(java.util.Locale.ROOT).contains("unreviewed")
                    ? detail + " Set the minimum footprint to 1 or choose Show all dots to review every detection."
                    : detail);
        }
    }

    private void chooseExportFolder() {
        final String issue = exportIssue();
        if (!issue.isEmpty()) {
            status.setText(issue);
            refreshControls();
            return;
        }
        if (!ensureCurrent("export reviewed counts")) return;
        if (!runMatchesCurrentOutline()) {
            status.setText("The saved prediction no longer matches this outline. Keep the review draft and run detection again.");
            refreshControls();
            return;
        }
        final JFileChooser chooser = new JFileChooser(directory.toFile());
        chooser.setDialogTitle("Choose a folder for the reviewed HIP counts");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showSaveDialog(window) != JFileChooser.APPROVE_OPTION) return;
        final Path output = chooser.getSelectedFile().toPath().toAbsolutePath();
        if (!ensureCurrent("export reviewed counts")) return;
        final String secondIssue = exportIssue();
        if (!secondIssue.isEmpty()) {
            status.setText(secondIssue);
            refreshControls();
            return;
        }
        if (!runMatchesCurrentOutline()) {
            status.setText("The saved prediction no longer matches this outline. Keep the review draft and run detection again.");
            refreshControls();
            return;
        }
        final String selectedRun = runId;
        final DetectionReview selectedReview = review;
        startTask("Exporting exact HIP masks and reviewed counts…", (cancelled, progress) -> {
            if (cancelled.getAsBoolean() || !checkCurrent()) {
                throw new CancellationException("Section changed before count export; no current export was published.");
            }
            return job.exportReviewed(selectedRun, selectedReview, output,
                    () -> cancelled.getAsBoolean() || !checkCurrent(),
                    (label, fraction) -> progress.accept(label));
        }, result -> status.setText("Reviewed counts saved: " + result.directory()));
    }

    private void decideSelected(final DetectionReview.Decision decision) {
        final int row = objects.getSelectedRow();
        if (review == null || row < 0 || row >= objectModel.getRowCount()) return;
        final String id = String.valueOf(objectModel.getValueAt(row, 0));
        changeReview(() -> review.decide(id, decision));
    }

    private void changeReview(final Runnable edit) {
        if (review == null || !ensureCurrent("edit object decisions")) return;
        try {
            edit.run();
            rebuildObjects();
            scheduleCounts();
            refreshControls();
        } catch (RuntimeException error) {
            status.setText(message(error));
        }
    }

    private void reviewChangedFromCanvas() {
        rebuildObjects();
        scheduleCounts();
        refreshControls();
    }

    private void rebuildObjects() {
        final int selected = objects.getSelectedRow();
        final String selectedId = selected >= 0 && selected < objectModel.getRowCount()
                ? String.valueOf(objectModel.getValueAt(selected, 0)) : canvas.selectedCellId();
        objectModel.setRowCount(0);
        if (review != null) {
            for (final DetectionReview.ObjectEdit object : canvas.visibleObjects()) {
                final var samples = review.originalFootprintSamples(object.id());
                objectModel.addRow(new Object[]{object.id(),
                        samples.isPresent() ? samples.getAsLong() : "Manual",
                        object.decision(), round(object.x()), round(object.y()),
                        round(object.z()), object.manual() ? "Yes" : "No",
                        object.touchesCropBoundary() ? "Yes" : "No"});
            }
        }
        if (selectedId != null) {
            for (int row = 0; row < objectModel.getRowCount(); row++) {
                if (selectedId.equals(objectModel.getValueAt(row, 0))) {
                    objects.setRowSelectionInterval(row, row);
                    break;
                }
            }
        }
        updateReviewSummary();
        refreshControls();
    }

    private void selectObjectRow(final String id) {
        if (id == null) return;
        for (int row = 0; row < objectModel.getRowCount(); row++) {
            if (id.equals(objectModel.getValueAt(row, 0))) {
                objects.getSelectionModel().setSelectionInterval(row, row);
                objects.scrollRectToVisible(objects.getCellRect(row, 0, true));
                return;
            }
        }
    }

    private void updateReviewSummary() {
        if (review == null) {
            reviewSummary.setText(runId == null ? "No current prediction loaded." : "Opening saved prediction…");
            return;
        }
        final var snapshot = review.snapshot();
        final long acceptedCount = snapshot.objects().stream()
                .filter(object -> object.decision() == DetectionReview.Decision.ACCEPTED).count();
        final long rejectedCount = snapshot.objects().stream()
                .filter(object -> object.decision() == DetectionReview.Decision.REJECTED).count();
        final long pendingCount = snapshot.objects().stream()
                .filter(object -> object.decision() == DetectionReview.Decision.UNREVIEWED).count();
        final long visibleCount = canvas.visibleObjects().size();
        reviewSummary.setText(acceptedCount + " accepted · " + rejectedCount
                + " rejected · " + pendingCount + " still unreviewed"
                + (snapshot.complete() ? " · review finished" : " · review not finished")
                + " · showing " + visibleCount + "/" + snapshot.objects().size()
                + " dots (minimum " + minimumFootprint() + " samples; manual dots always shown)");
    }

    private long minimumFootprint() {
        return ((Number) minimumFootprint.getValue()).longValue();
    }

    private void updateDisplayFilter() {
        canvas.setMinimumFootprintSamples(minimumFootprint());
        rebuildObjects();
        refreshControls();
    }

    private void scheduleCounts() {
        final long token = ++countGeneration;
        if (countCancellation != null) countCancellation.set(true);
        if (closed || closing) return;
        final AtomicBoolean cancellation = new AtomicBoolean();
        countCancellation = cancellation;
        final AnalysisJob base = job.analysisJob();
        final AnalysisJob displayJob = withRegions(base, outlineDraft);
        final DetectionReview.Snapshot snapshot = review == null ? null : review.snapshot();
        final boolean objectModelAvailable = job.preset().objectModel() != null;
        final var originalCentres = review == null ? List.<RegionalMeasurements.ObjectCentre>of()
                : review.originalInstances().stream().map(o -> new RegionalMeasurements.ObjectCentre(
                        Long.toString(o.id()), o.x(), o.y(), o.z())).toList();
        final List<RegionalMeasurements.ObjectCentre> accepted = snapshot == null
                ? List.of() : snapshot.objects().stream()
                        .filter(object -> object.decision() == DetectionReview.Decision.ACCEPTED)
                        .map(object -> new RegionalMeasurements.ObjectCentre(object.id(),
                                object.x(), object.y(), object.z())).toList();
        final Optional<List<RegionalMeasurements.ObjectCentre>> countInput = snapshot == null
                || !objectModelAvailable ? Optional.empty() : Optional.of(accepted);
        final var calibration = job.densityAvailable()
                ? displayJob.measurementCalibration() : null;
        countWorker = new SwingWorker<>() {
            @Override protected List<CountRow> doInBackground() {
                final var masks = RegionalCountMeasurements.rasterize(displayJob,
                        cancellation::get);
                final List<RegionalMeasurements.Result> measured = RegionalMeasurements.measure(
                        masks.regions(), displayJob.selection().mode() == AnalysisSelection.Mode.STACK_3D,
                        calibration, countInput, cancellation::get);
                final var proposed = RegionalCountMeasurements.counts(job.sides(), masks,
                        originalCentres, cancellation::get);
                final Map<String, RegionalCountSide> sideByRegion = new HashMap<>();
                job.sides().forEach(side -> sideByRegion.put(side.roiId(), side));
                final List<CountRow> rows = new ArrayList<>();
                for (final var result : measured) {
                    if (cancellation.get()) throw new CancellationException("Count display recalculation cancelled");
                    final RegionalCountSide side = sideByRegion.get(result.regionId());
                    final String label = side == null ? result.side() : sideLabel(side);
                    final Double area = displayJob.selection().mode() == AnalysisSelection.Mode.STACK_3D
                            ? result.volumeMm3() : result.areaMm2();
                    final Double density = displayJob.selection().mode() == AnalysisSelection.Mode.STACK_3D
                            ? result.objectsPerMm3() : result.objectsPerMm2();
                    rows.add(new CountRow(result.regionId(), label, result.sampleCount(),
                            side == null || countInput.isEmpty() ? null : proposed.get(side.visibleSide()),
                            result.objectCount(), area, snapshot != null && snapshot.complete() ? density : null));
                }
                return List.copyOf(rows);
            }

            @Override protected void done() {
                if (countWorker == this) {
                    countWorker = null;
                    countCancellation = null;
                }
                if (closed || cancellation.get() || token != countGeneration) return;
                try {
                    installCounts(get(), snapshot != null && objectModelAvailable);
                } catch (Exception error) {
                    status.setText(message(error));
                }
            }
        };
        countWorker.execute();
    }

    private void installCounts(final List<CountRow> rows, final boolean measuredObjects) {
        countModel.setRowCount(0);
        for (final CountRow row : rows) {
            countModel.addRow(new Object[]{row.side(), row.pixels(),
                    row.proposed() == null ? "Unmeasured" : row.proposed(),
                    row.accepted() == null ? "Unmeasured" : row.accepted(),
                    row.area() == null ? "Unavailable" : format(row.area()),
                    row.density() == null ? "Unavailable" : format(row.density())});
        }
        final boolean stack = job.analysisJob().selection().mode() == AnalysisSelection.Mode.STACK_3D;
        final String denominator = stack ? "exact mask voxel denominator" : "exact mask pixel denominator";
        final String calibrationText = job.densityAvailable()
                ? "physical density when calibration is valid"
                : "physical density omitted · scale uncertain";
        countSummary.setText((measuredObjects ? "Accepted object centres" : "Cell count unavailable")
                + " · " + denominator + " · " + calibrationText
                + " · display filtering does not change counts");
        countSummary.setToolTipText(job.densityAvailable()
                ? "Density uses saved physical XY calibration."
                : String.join("; ", job.provenance().scaleReasons()));
    }

    private static AnalysisJob withRegions(final AnalysisJob base,
            final List<AnalysisRoi> regions) {
        return new AnalysisJob(base.schema(), base.jobId(), base.animalId(),
                base.sectionId(), base.sourceTitle(), base.source(), base.sourceContext(),
                base.alignmentRevision(), base.roiRevision(), base.alignmentAccepted(),
                base.selection(), regions, base.objectsProvided(), base.objects(),
                base.objectProvenance(), base.zSpacingEvidence(), base.planeContext());
    }

    private <T> void startTask(final String label, final BackgroundTask<T> action,
            final Consumer<T> completed) {
        startTask(label, action, completed, null);
    }

    private <T> void startTask(final String label, final BackgroundTask<T> action,
            final Consumer<T> completed, final Consumer<Throwable> failed) {
        if (worker != null || taskStarting || closing || closed) return;
        if (!ensureCurrent(label.toLowerCase(java.util.Locale.ROOT))) {
            if (failed != null) failed.accept(new IllegalStateException(status.getText()));
            return;
        }
        final AtomicBoolean cancellation = new AtomicBoolean();
        taskCancellation = cancellation;
        taskStarting = true;
        status.setText(label);
        refreshControls();
        // The Bio-Formats reader is shared with the image canvas. Pause the
        // canvas and wait for its current render before detection or export.
        canvas.pauseAndWhenIdle(() -> {
            taskStarting = false;
            if (closed) return;
            if (closing || cancellation.get()) {
                taskCancellation = null;
                if (closing) finishClose();
                else {
                    canvas.resume();
                    status.setText("Task cancelled before it started.");
                    refreshControls();
                    if (failed != null) failed.accept(new CancellationException(
                            "Task cancelled before it started."));
                    continueCloseRequestWhenIdle();
                }
                return;
            }
            final SwingWorker<T, String> task = new SwingWorker<>() {
                @Override protected T doInBackground() throws Exception {
                    return action.run(() -> cancellation.get() || !checkCurrent(), this::publish);
                }

                @Override protected void process(final List<String> messages) {
                    if (!messages.isEmpty() && !closing && !closed) {
                        status.setText(messages.get(messages.size() - 1));
                    }
                }

                @Override protected void done() {
                    if (worker == this) {
                        worker = null;
                        taskCancellation = null;
                    }
                    if (!closing && !closed) {
                        try {
                            final T result = get();
                            if (checkCurrent()) completed.accept(result);
                            else {
                                final IllegalStateException stale = new IllegalStateException(
                                        "Section alignment changed. The finished action belongs to the captured version; reopen the queue to continue.");
                                status.setText(stale.getMessage());
                                if (failed != null) failed.accept(stale);
                            }
                        } catch (Exception error) {
                            final Throwable cause = error.getCause() == null ? error : error.getCause();
                            status.setText(message(cause));
                            if (failed != null) failed.accept(cause);
                        }
                        canvas.resume();
                        refreshControls();
                        continueCloseRequestWhenIdle();
                    }
                    if (closing) finishClose();
                }
            };
            worker = task;
            task.execute();
            refreshControls();
        });
    }

    private boolean canExport() {
        return exportIssue().isEmpty() && worker == null && !closing && current;
    }

    private String exportIssue() {
        if (review == null || runId == null || outlineDirty()) {
            return "Use a saved prediction for the current outline, with no unsaved outline edits.";
        }
        if (job.preset().objectModel() == null) {
            return "This preset has no cell-identification model; individual cell counts are not available.";
        }
        if (!review.snapshot().complete()) return "Finish the object review before exporting counts.";
        if (savedReviewSnapshot == null || !savedReviewSnapshot.equals(review.snapshot())) {
            return "Save the latest object decisions before exporting counts.";
        }
        return "";
    }

    private void refreshControls() {
        if (closed || closing) return;
        current = checkCurrent();
        freshness.setText(current
                ? "Section source and saved alignment are current."
                : "Section or alignment changed · review edits and export are paused.");
        if (!current) {
            if (canvas.tool() != RegionalCountReviewCanvas.Tool.SELECT) {
                canvas.setTool(RegionalCountReviewCanvas.Tool.SELECT);
                selectTool.setSelected(true);
            }
            if (status.getText().isBlank() || status.getText().equals("Opening saved count review…")) {
                status.setText("Section alignment changed. Close this review and prepare the section again.");
            }
        }
        final boolean idle = worker == null && !taskStarting;
        final boolean canEdit = current && idle;
        final boolean dirty = outlineDirty();
        applyOutline.setEnabled(canEdit && dirty);
        discardOutline.setEnabled(canEdit && dirty);
        runDetection.setEnabled(canEdit && !dirty && runId == null);
        saveReview.setEnabled(canEdit && review != null && runId != null
                && !review.snapshot().equals(savedReviewSnapshot));
        finishReview.setEnabled(canEdit && review != null && !review.snapshot().complete());
        accept.setEnabled(canEdit && review != null && objects.getSelectedRow() >= 0);
        reject.setEnabled(canEdit && review != null && objects.getSelectedRow() >= 0);
        undo.setEnabled(canEdit && review != null);
        redo.setEnabled(canEdit && review != null);
        selectTool.setEnabled(current && idle);
        addTool.setEnabled(current && idle && review != null && job.preset().objectModel() != null);
        outlineTool.setEnabled(current && idle);
        panTool.setEnabled(true);
        export.setEnabled(canExport());
        cancel.setEnabled((worker != null || taskStarting) && !closing);
        minimumFootprint.setEnabled(review != null && idle && !closing);
        showAllDots.setEnabled(review != null && idle && !closing && minimumFootprint() != 1);
        updateReviewSummary();
    }

    private boolean ensureCurrent(final String action) {
        if (!checkCurrent()) {
            current = false;
            refreshControls();
            status.setText("Section or alignment changed. Reopen the queue before you " + action + ".");
            return false;
        }
        return true;
    }

    private boolean runMatchesCurrentOutline() {
        if (runId != null && job.currentRunId().filter(runId::equals).isPresent()) return true;
        runId = null;
        return false;
    }

    private boolean outlineDirty() {
        return !outlineDraft.equals(job.analysisJob().regions())
                || appliedRoiRevision != job.analysisJob().roiRevision();
    }

    private boolean checkCurrent() {
        return currentNow() && source.snapshot().equals(job.analysisJob().source());
    }

    private boolean currentNow() {
        try { return isCurrent.getAsBoolean(); }
        catch (RuntimeException failure) { return false; }
    }

    private void cancelTask() {
        if (taskCancellation != null) {
            taskCancellation.set(true);
            status.setText(closing ? "Stopping current task before closing…" : "Cancelling current task…");
        }
    }

    private void requestClose() {
        if (closing || closed) return;
        if (saveForClose) return;
        if (!hasUnsavedChanges()) {
            beginClose();
            return;
        }
        if (worker != null || taskStarting) {
            closePromptWhenIdle = true;
            status.setText("Finishing the current action before asking about unsaved edits…");
            return;
        }
        promptBeforeClose();
    }

    private void promptBeforeClose() {
        closePromptWhenIdle = false;
        final CloseChoice choice = closePrompt.choose(window);
        if (choice == null || choice == CloseChoice.KEEP_EDITING) return;
        if (choice == CloseChoice.DISCARD) {
            beginClose();
            return;
        }
        saveForClose = true;
        saveDirtyChangesBeforeClose();
    }

    private void saveDirtyChangesBeforeClose() {
        if (!saveForClose || closing || closed) return;
        if (!ensureCurrent("save unsaved changes")) {
            saveForCloseFailed(new IllegalStateException(status.getText()));
            return;
        }
        if (worker != null || taskStarting) {
            closePromptWhenIdle = true;
            return;
        }
        // Save object decisions first: applying an outline draft invalidates the
        // current prediction in the panel, but the decisions still belong to
        // that saved prediction and can be safely retained on its run.
        if (reviewDirty()) {
            saveReview(this::saveDirtyChangesBeforeClose,
                    this::saveForCloseFailed);
            return;
        }
        if (outlineDirty()) {
            applyOutlineDraft(this::saveDirtyChangesBeforeClose,
                    this::saveForCloseFailed);
            return;
        }
        if (job.savePending()) {
            startTask("Retrying the pending count-review save…", (cancelled, progress) -> {
                if (cancelled.getAsBoolean()) throw new CancellationException(
                        "Count-review save cancelled");
                return job.save(directory);
            }, saved -> {
                status.setText("Pending count-review changes saved.");
                saveDirtyChangesBeforeClose();
            }, this::saveForCloseFailed);
            return;
        }
        saveForClose = false;
        beginClose();
    }

    private void saveForCloseFailed(final Throwable failure) {
        saveForClose = false;
        if (failure != null && failure.getMessage() != null) {
            status.setText(message(failure));
        }
        refreshControls();
    }

    private boolean hasUnsavedChanges() {
        return outlineDirty() || reviewDirty() || job.savePending();
    }

    private boolean reviewDirty() {
        return review != null && !Objects.equals(savedReviewSnapshot, review.snapshot());
    }

    private static void runAfterSave(final Runnable afterSave) {
        if (afterSave != null) SwingUtilities.invokeLater(afterSave);
    }

    private void continueCloseRequestWhenIdle() {
        if (!closePromptWhenIdle || worker != null || taskStarting || closing || closed) return;
        closePromptWhenIdle = false;
        if (saveForClose) saveDirtyChangesBeforeClose();
        else requestClose();
    }

    private static CloseChoice showClosePrompt(final java.awt.Component owner) {
        final Object[] choices = {"Save", "Discard", "Keep editing"};
        final int selected = JOptionPane.showOptionDialog(owner,
                "This review has unsaved cell decisions or HIP outline edits.",
                "Unsaved HIP count review edits", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, choices, choices[2]);
        return switch (selected) {
            case 0 -> CloseChoice.SAVE;
            case 1 -> CloseChoice.DISCARD;
            default -> CloseChoice.KEEP_EDITING;
        };
    }

    private JFrame ensureWindow() {
        if (window == null) window = new JFrame("AtlasAlign · HIP count review");
        return window;
    }

    private void beginClose() {
        if (closing || closed) return;
        saveForClose = false;
        closePromptWhenIdle = false;
        closing = true;
        freshnessTimer.stop();
        if (countCancellation != null) countCancellation.set(true);
        if (taskCancellation != null) {
            taskCancellation.set(true);
            status.setText("Stopping current task before closing…");
            cancel.setEnabled(false);
            setEnabled(false);
            return;
        }
        finishClose();
    }

    private void finishClose() {
        if (!closing || releaseScheduled || closed || worker != null || taskStarting) return;
        releaseScheduled = true;
        canvas.closeWhenIdle(() -> {
            if (closed) return;
            closed = true;
            if (window != null) window.dispose();
            onClose.run();
        });
    }

    @Override public void close() {
        if (SwingUtilities.isEventDispatchThread()) requestClose();
        else SwingUtilities.invokeLater(this::requestClose);
    }

    private static String sideLabel(final RegionalCountSide side) {
        final String visible = side.visibleSide() == RegionalCountSide.VisibleSide.IMAGE_LEFT
                ? "Image left" : "Image right";
        final String biology = side.biologicalSide() == org.atlasalign.application.roi.ReviewerRoiSide.UNKNOWN
                ? "biology unknown" : side.biologicalSide().displayName();
        return visible + " · " + biology;
    }

    private static String round(final double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    private static String format(final double value) {
        return String.format(java.util.Locale.ROOT, "%.5g", value);
    }

    private static String message(final Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
    }
}
