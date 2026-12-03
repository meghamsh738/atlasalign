package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.export.SourcePixelReader;

/** Retained section-local analysis UI. Returning to alignment does not discard this workspace. */
public final class AnalysisWorkspacePanel extends JPanel implements AutoCloseable {
    private final Supplier<AnalysisJob> capture;
    private final AnalysisService service;
    private AnalysisJob base;
    private final JTextField animal = new JTextField(16);
    private final JComboBox<AnalysisSelection.Mode> mode = new JComboBox<>(AnalysisSelection.Mode.values());
    private final JSpinner firstZ, lastZ, frame;
    private final JLabel scope = new JLabel();
    private final JLabel status = new JLabel("Set up your input, then measure and prepare it.");
    private final JTextArea calibration = new JTextArea(2, 72);
    private final JLabel sourceSummary = new JLabel();
    private final JTextArea modeGuidance = new JTextArea(3, 48);
    private final JPanel modeGuidanceRow = new JPanel(new BorderLayout(8, 3));
    private final JPanel identityAndCalibration = new JPanel(new BorderLayout(5, 5));
    private final JCheckBox verifiedZ = new JCheckBox("I verified the source Z spacing against acquisition metadata");
    private final JLabel objectStatus = new JLabel("Objects: not measured");
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final JButton run = button("Measure and prepare input…", "analysisRun");
    private final JButton cancel = button("Cancel calculation", "analysisCancel");
    private final JButton refresh = button("Use current ROIs", "analysisRefresh");
    private final JButton save = button("Save setup…", "analysisSave");
    private final JButton reopen = button("Open setup…", "analysisOpen");
    private final JButton returnToSection = button("Back to section review", "analysisReturnToSection");
    private Runnable returnToSectionAction;
    private final DefaultTableModel channelModel;
    private final JTable channels;
    private final DefaultTableModel resultsModel = new DefaultTableModel(new Object[]{"ROI", "Side", "Pixels / voxels", "Objects", "Area / volume", "Density", "Status"}, 0) {
        @Override public boolean isCellEditable(final int r, final int c) { return false; }
    };
    private final JTable results = new JTable(resultsModel);
    private final MaskMap map = new MaskMap();
    private final JTextArea details = new JTextArea(4, 30);
    private final JTextArea resultFreshness = new JTextArea(1, 60);
    private final JTabbedPane tabs = new JTabbedPane();
    private final List<JComponent> editControls = new ArrayList<>();
    private List<RegionalMeasurements.ObjectCentre> objects = List.of();
    private boolean objectsProvided;
    private String objectProvenance = "";
    private boolean closed;
    private AtomicBoolean cancellation;
    private SwingWorker<AnalysisService.Result, Void> worker;
    private long generation;
    private long started;
    private final Timer timer;
    private double fraction;
    private String stage = "Ready";
    private AnalysisService.Result lastResult;
    private AnalysisJob displayedResultJob;
    private boolean restoring;
    private boolean restoredHistoricalProjection;
    private DetectionPanel detection;
    private CellsPanel cells;
    private final Runnable checkCuttingPlane;
    private org.atlasalign.plugin.analysis.cci.CciWorkspacePanel cci;

    public AnalysisWorkspacePanel(final Supplier<AnalysisJob> capture, final SourcePixelReader source) {
        this(capture, source, null);
    }

    public AnalysisWorkspacePanel(final Supplier<AnalysisJob> capture, final SourcePixelReader source, final Runnable checkCuttingPlane) {
        this(capture, source, checkCuttingPlane, null, null);
    }

    /** AtlasAlign-integrated cell workflow with the same captured image and ROI snapshot. */
    public AnalysisWorkspacePanel(final Supplier<AnalysisJob> capture, final SourcePixelReader source,
            final Runnable checkCuttingPlane, final ImagePlus sourceImage) {
        this(capture, source, checkCuttingPlane, sourceImage, sourceImage == null ? null : new CellsWorkflow());
    }

    /** Injection point for tests and alternate local detector libraries. */
    public AnalysisWorkspacePanel(final Supplier<AnalysisJob> capture, final SourcePixelReader source,
            final Runnable checkCuttingPlane, final ImagePlus sourceImage, final CellsWorkflow cellsWorkflow) {
        super(new BorderLayout(10, 10));
        this.checkCuttingPlane = checkCuttingPlane;
        this.capture = capture; service = new AnalysisService(source); base = capture.get();
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        setPreferredSize(new Dimension(960, 650));
        final var metadata = base.source().metadata();
        firstZ = new JSpinner(new SpinnerNumberModel(base.selection().firstSlice(), 1, metadata.slices(), 1));
        lastZ = new JSpinner(new SpinnerNumberModel(base.selection().lastSlice(), 1, metadata.slices(), 1));
        frame = new JSpinner(new SpinnerNumberModel(base.selection().frame(), 1, metadata.frames(), 1));
        channelModel = new DefaultTableModel(new Object[]{"Use", "Source channel", "Marker / signal name"}, 0) {
            @Override public Class<?> getColumnClass(final int c) { return c == 0 ? Boolean.class : c == 1 ? Integer.class : String.class; }
            @Override public boolean isCellEditable(final int r, final int c) { return c != 1; }
        };
        for (int c = 1; c <= metadata.channels(); c++) channelModel.addRow(new Object[]{true, c, "Signal C" + c});
        channels = new JTable(channelModel); channels.setName("analysisChannels"); channels.setRowHeight(25);
        channels.getColumnModel().getColumn(0).setMaxWidth(55); channels.getColumnModel().getColumn(1).setMaxWidth(125); channels.getColumnModel().getColumn(1).setPreferredWidth(115);
        watchDraftEditor(channels.getDefaultEditor(String.class));
        animal.setName("analysisAnimal"); mode.setName("analysisMode"); mode.setSelectedItem(base.selection().mode());
        firstZ.setName("analysisFirstZ"); lastZ.setName("analysisLastZ"); frame.setName("analysisFrame");
        calibration.setName("analysisCalibrationSummary"); calibration.setEditable(false); calibration.setLineWrap(true);
        calibration.setWrapStyleWord(true); calibration.setOpaque(false); calibration.setFocusable(false);
        modeGuidance.setName("analysisModeGuidance"); modeGuidance.setEditable(false); modeGuidance.setLineWrap(true);
        modeGuidance.setWrapStyleWord(true); modeGuidance.setOpaque(false); modeGuidance.setFocusable(false);
        resultFreshness.setName("analysisResultFreshness"); resultFreshness.setEditable(false);
        resultFreshness.setLineWrap(true); resultFreshness.setWrapStyleWord(true);
        resultFreshness.setOpaque(false); resultFreshness.setFocusable(false);
        modeGuidanceRow.setName("analysisModeGuidanceRow");
        modeGuidanceRow.add(new JLabel("Input check"), BorderLayout.WEST); modeGuidanceRow.add(modeGuidance);
        verifiedZ.setName("analysisVerifiedZ");
        verifiedZ.setToolTipText("Required for physical 3D volume and density. ImageJ's default depth of 1 is not a measured interval. Leave unchecked if unknown.");
        mode.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(final JList<?> list, final Object value,
                    final int index, final boolean selected, final boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof AnalysisSelection.Mode m) setText(switch (m) {
                    case PLANE_2D -> "Single plane (2D)";
                    case PROJECTION_2D -> "Already-created projection (2D)";
                    case STACK_3D -> "Raw Z stack (3D)";
                });
                return this;
            }
        });
        final JPanel identity = new JPanel(new GridLayout(0, 2, 8, 7));
        identity.add(new JLabel("Animal ID (optional)")); identity.add(animal);
        identity.add(new JLabel("Input type")); identity.add(mode);
        identity.add(new JLabel("Depth range (Z) · first / last")); final JPanel zs = new JPanel(new GridLayout(1, 2, 6, 0)); zs.add(firstZ); zs.add(lastZ); identity.add(zs);
        firstZ.setToolTipText("First optical depth plane within this tissue section, not the section number on the slide.");
        lastZ.setToolTipText("Last optical depth plane to include. A single-plane analysis uses one depth only.");
        identity.add(new JLabel("Time point")); identity.add(frame);
        final JPanel channelPanel = new JPanel(new BorderLayout(5, 5));
        channelPanel.setBorder(BorderFactory.createTitledBorder("Channels · output follows this order"));
        final JScrollPane channelScroll = new JScrollPane(channels); channelScroll.setColumnHeaderView(channels.getTableHeader()); channelScroll.setPreferredSize(new Dimension(400, 125));
        channelPanel.add(channelScroll);
        final JButton up = button("Move up", "analysisChannelUp"), down = button("Move down", "analysisChannelDown");
        up.addActionListener(e -> moveChannel(-1)); down.addActionListener(e -> moveChannel(1));
        final JPanel order = row(up, down); channelPanel.add(order, BorderLayout.SOUTH);
        identityAndCalibration.add(identity, BorderLayout.NORTH);
        identityAndCalibration.add(verifiedZ, BorderLayout.SOUTH);
        final JPanel input = new JPanel(new BorderLayout(8, 8)); input.add(identityAndCalibration, BorderLayout.NORTH); input.add(channelPanel);
        final JButton importObjects = button("Import object centres…", "analysisImportObjects");
        final JButton clearObjects = button("Clear objects", "analysisClearObjects");
        importObjects.addActionListener(e -> chooseObjects()); clearObjects.addActionListener(e -> { objects = List.of(); objectsProvided = false; objectProvenance = ""; updateScope(); });
        final JPanel objectPanel = new JPanel(new BorderLayout(5, 5)); objectPanel.add(row(importObjects, clearObjects), BorderLayout.NORTH); objectPanel.add(objectStatus);
        objectPanel.setBorder(BorderFactory.createTitledBorder("Reviewed objects · import or use the ilastik tab"));
        input.add(objectPanel, BorderLayout.SOUTH);
        final JPanel setup = new WidthTrackingPanel(); setup.add(input);
        final JTextArea guidance = text("Measure the opened source pixels inside your exact ROI masks.\n"
                + "Already-created projections produce 2D measurements. Raw stacks retain every selected depth plane (Z).\n"
                + "For stacks, the same outline is used at each chosen depth unless you saved depth-specific outlines.\n"
                + "To measure physical area or volume, check the pixel size from the microscope or scanner first.");
        final JPanel setupBottom = new JPanel(new BorderLayout(5, 5)); setupBottom.add(guidance);
        setup.add(setupBottom, BorderLayout.SOUTH);
        tabs.addTab("1  Set up", new JScrollPane(setup));
        results.setName("analysisResults"); results.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        results.setRowHeight(25); results.getColumnModel().getColumn(0).setPreferredWidth(180);
        results.getSelectionModel().addListSelectionListener(e -> { map.selected = results.getSelectedRow(); map.repaint(); });
        final JScrollPane resultScroll = new JScrollPane(results); resultScroll.setColumnHeaderView(results.getTableHeader());
        for (int c = 2; c < 6; c++) results.getColumnModel().getColumn(c).setPreferredWidth(105);
        results.getColumnModel().getColumn(6).setPreferredWidth(140);
        final var numericRenderer = new javax.swing.table.DefaultTableCellRenderer() {
            @Override protected void setValue(final Object value) {
                setText(value instanceof Double d ? String.format(java.util.Locale.ROOT, "%.6g", d) : value == null ? "Unavailable" : value.toString());
                setToolTipText(value == null ? "Not available for this input/calibration" : value.toString());
            }
        };
        for (int c = 4; c < 6; c++) results.getColumnModel().getColumn(c).setCellRenderer(numericRenderer);
        final JSplitPane resultSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, resultScroll, map);
        resultSplit.setResizeWeight(.45); resultSplit.setDividerLocation(190);
        details.setEditable(false); details.setLineWrap(true); details.setWrapStyleWord(true);
        final JPanel review = new JPanel(new BorderLayout(8, 8)); review.add(resultFreshness, BorderLayout.NORTH);
        review.add(resultSplit); review.add(new JScrollPane(details), BorderLayout.SOUTH);
        tabs.addTab("2  Review measurements", review);
        final JPanel header = new JPanel(new BorderLayout(6, 6));
        final JLabel title = new JLabel("Analyze · input and regional measurements"); title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, 19f));
        final JPanel titleRow = new JPanel(new BorderLayout(8, 0));
        titleRow.add(title, BorderLayout.WEST);
        returnToSection.setEnabled(false);
        returnToSection.addActionListener(e -> {
            final Runnable action = returnToSectionAction;
            if (action != null) action.run();
        });
        header.add(titleRow, BorderLayout.NORTH);
        final JPanel sub = new JPanel(new GridLayout(0, 1, 0, 4)); sub.add(scope); sub.add(sourceSummary); sub.add(calibration); header.add(sub);
        add(header, BorderLayout.NORTH); add(tabs);
        status.setName("analysisStatus");
        progress.setStringPainted(true); progress.setName("analysisProgress"); progress.setString("Ready");
        final JPanel footer = new JPanel(new BorderLayout(6, 5));
        footer.add(row(refresh, save, reopen), BorderLayout.NORTH);
        final JPanel runStatus = new JPanel(new BorderLayout(6, 4)); runStatus.add(row(run, cancel), BorderLayout.NORTH);
        runStatus.add(status, BorderLayout.SOUTH);
        final JPanel progressAndRun = new JPanel(new BorderLayout(6, 5)); progressAndRun.add(progress); progressAndRun.add(runStatus, BorderLayout.SOUTH);
        footer.add(progressAndRun);
        add(footer, BorderLayout.SOUTH);
        cancel.setEnabled(false);
        editControls.addAll(List.of(animal, mode, firstZ, lastZ, frame, verifiedZ, channels, up, down, importObjects, clearObjects, refresh, save, reopen));
        animal.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(final DocumentEvent e) { updateResultFreshness(); }
            @Override public void removeUpdate(final DocumentEvent e) { updateResultFreshness(); }
            @Override public void changedUpdate(final DocumentEvent e) { updateResultFreshness(); }
        });
        watchDraftEditor(firstZ.getEditor()); watchDraftEditor(lastZ.getEditor()); watchDraftEditor(frame.getEditor());
        channelModel.addTableModelListener(e -> updateResultFreshness());
        mode.addActionListener(e -> { if (!restoring) restoredHistoricalProjection = false; updateMode(); updateResultFreshness(); });
        firstZ.addChangeListener(e -> {
            if (!restoring) restoredHistoricalProjection = false;
            if (mode.getSelectedItem() != AnalysisSelection.Mode.STACK_3D) lastZ.setValue(firstZ.getValue());
            updateModeGuidance();
            updateResultFreshness();
        });
        lastZ.addChangeListener(e -> {
            if (!restoring) restoredHistoricalProjection = false;
            updateModeGuidance();
            updateResultFreshness();
        });
        frame.addChangeListener(e -> updateResultFreshness());
        verifiedZ.addActionListener(e -> { updateCalibrationSummary(); updateResultFreshness(); });
        refresh.addActionListener(e -> refreshRois());
        save.addActionListener(e -> chooseSave()); reopen.addActionListener(e -> chooseOpen());
        run.addActionListener(e -> { final Path folder = choose(true, false); if (folder != null) start(folder); });
        cancel.addActionListener(e -> cancelCalculation());
        tabs.addChangeListener(e -> updateResultFreshness());
        timer = new Timer(200, e -> showProgress());
        updateScope(); updateMode();
        final JPanel measurements = new JPanel(new BorderLayout(8, 8));
        remove(header); remove(tabs); remove(footer);
        measurements.add(header, BorderLayout.NORTH); measurements.add(tabs); measurements.add(footer, BorderLayout.SOUTH);
        tabs.setName("analysisMeasurementTabs");
        final JTabbedPane analyses = new JTabbedPane(); analyses.setName("analysisTasks");
        analyses.addTab("Input & measurements", measurements);
        detection = new DetectionPanel(this::currentJob, this::isCurrent, source, job -> {
            restore(job);
            status.setText("Reviewed objects ready. Choose Measure and prepare input to save regional counts and exact masks.");
        });
        detection.setWorkflowNavigation(() -> { analyses.setSelectedIndex(0); tabs.setSelectedIndex(0); },
                () -> { analyses.setSelectedIndex(0); tabs.setSelectedIndex(lastResult == null ? 0 : 1); });
        detection.setCountExporter(job -> {
            final boolean started = exportReviewedCounts(job, () -> choose(true, false));
            if (started) analyses.setSelectedIndex(0);
            return started;
        });
        if (sourceImage != null && cellsWorkflow != null) {
            cells = new CellsPanel(sourceImage, this::currentJob, this::isCurrent, cellsWorkflow);
            analyses.addTab("Cells & markers", cells);
            analyses.addTab("Cells & markers · ilastik", detection);
        } else {
            analyses.addTab("Cells & markers · ilastik", detection);
        }
        final JPanel cciHolder = new JPanel(new BorderLayout());
        analyses.addTab("CCI tissue loss", cciHolder);
        analyses.addTab("Regional summaries", new RegionalSeriesPanel());
        analyses.addChangeListener(e -> {
            updateResultFreshness();
            if (analyses.getSelectedComponent() == detection) detection.refreshSharedInput();
            if (analyses.getSelectedComponent() == cells) cells.refreshSharedInput();
            if (analyses.getSelectedComponent() == cciHolder && cci == null) {
                try { cci = new org.atlasalign.plugin.analysis.cci.CciWorkspacePanel(this::currentJob, source, checkCuttingPlane, () -> capture.get().planeContext()); cciHolder.add(cci); cciHolder.revalidate(); }
                catch (RuntimeException error) { cciHolder.removeAll(); cciHolder.add(new JLabel(error.getMessage())); }
            }
            if (analyses.getSelectedComponent() == cciHolder && cci != null) cci.refreshPlaneReview();
        });
        final JPanel workspaceNavigation = new JPanel(new BorderLayout(8, 0));
        workspaceNavigation.setName("analysisWorkspaceNavigation");
        workspaceNavigation.add(new JLabel("Analyze — " + base.sectionId()), BorderLayout.WEST);
        workspaceNavigation.add(returnToSection, BorderLayout.EAST);
        add(workspaceNavigation, BorderLayout.NORTH);
        add(analyses, BorderLayout.CENTER);
    }
    private static JButton button(final String text, final String name) { final JButton b = new JButton(text); b.setName(name); return b; }
    /** Connect the fixed header navigation button to the owning section coordinator. */
    public void setCellResultsFolder(final Supplier<Path> folder) {
        if (cells != null) cells.setProjectResultsFolder(folder);
    }

    public void setReturnToSection(final Runnable action) {
        returnToSectionAction = Objects.requireNonNull(action, "action");
        returnToSection.setEnabled(true);
    }
    private static JPanel row(final JComponent... components) { final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2)); for (final var c : components) p.add(c); return p; }
    private static JTextArea text(final String message) { final JTextArea t = new JTextArea(message); t.setEditable(false); t.setOpaque(false); t.setLineWrap(true); t.setWrapStyleWord(true); return t; }
    private void moveChannel(final int delta) {
        if (channels.isEditing() && !channels.getCellEditor().stopCellEditing()) return;
        final int i = channels.getSelectedRow(), to = i + delta;
        if (i >= 0 && to >= 0 && to < channelModel.getRowCount()) { channelModel.moveRow(i, i, to); channels.setRowSelectionInterval(to, to); }
    }
    private void updateMode() {
        final boolean stack = mode.getSelectedItem() == AnalysisSelection.Mode.STACK_3D;
        lastZ.setEnabled(stack && worker == null);
        final var c = base.source().metadata().calibration();
        verifiedZ.setVisible(stack);
        verifiedZ.setEnabled(stack && worker == null && c.pixelDepthStatus() == org.atlasalign.core.CalibrationFieldStatus.VALID
                && c.spatialUnitStatus() == org.atlasalign.core.CalibrationFieldStatus.VALID);
        if (!stack) lastZ.setValue(firstZ.getValue());
        updateModeGuidance();
        updateCalibrationSummary();
    }
    private void updateScope() {
        scope.setText("Section: " + base.sectionId() + " · " + base.regions().size() + " captured ROI(s) · revision " + base.roiRevision());
        final var summary = ImageInputSummary.from(base);
        sourceSummary.setText("Opened image: " + summary.sourceTitle() + " · " + summary.dimensions());
        sourceSummary.setToolTipText(summary.dimensions());
        updateCalibrationSummary(summary);
        objectStatus.setText(objectsProvided ? objects.size() + " reviewed object centre(s) loaded · source coordinates" : "Objects: not measured · counts remain blank");
        updateResultFreshness();
    }
    private void updateCalibrationSummary() { updateCalibrationSummary(ImageInputSummary.from(base)); }
    private void updateCalibrationSummary(final ImageInputSummary summary) {
        final boolean stack = mode.getSelectedItem() == AnalysisSelection.Mode.STACK_3D;
        final String depth = stack
                ? "Z spacing for 3D volume: " + (verifiedZ.isSelected()
                        ? "checked against acquisition metadata"
                        : "not verified against acquisition metadata")
                : "Z spacing is used only for 3D measurements.";
        calibration.setText(summary.physicalScale() + "\n" + depth);
        final String evidence = verifiedZ.isSelected()
                ? base.hasVerifiedZSpacing() ? base.zSpacingEvidence()
                        : "User checked this setup; confirmation is captured with the next analysis action"
                : "";
        calibration.setToolTipText(ImageInputSummary.calibrationTooltip(base.source().metadata().calibration(), evidence));
    }
    private void updateResultFreshness() {
        if (lastResult == null || displayedResultJob == null) {
            setResultFreshness("No measurement results are open. Run the current setup to create them.",
                    UIManager.getColor("Label.foreground"));
            return;
        }
        final AnalysisJob current;
        try {
            current = draftJob();
        } catch (RuntimeException error) {
            setResultFreshness("The current setup needs input corrections. Results below belong to the last valid captured setup.",
                    new Color(150, 60, 30));
            return;
        }
        final boolean capturedSourceAndRoisAreCurrent = isCurrent(displayedResultJob);
        if (capturedSourceAndRoisAreCurrent && sameMeasurementSetup(displayedResultJob, current)) {
            setResultFreshness("Displayed results match the current input setup.",
                    UIManager.getColor("Label.foreground"));
            return;
        }
        final ImageInputSummary captured = ImageInputSummary.from(displayedResultJob);
        if (!capturedSourceAndRoisAreCurrent) {
            setResultFreshness("Earlier captured results are shown below.\n"
                    + "Captured input: " + captured.modeAndRange()
                    + "\nThe current source, ROIs or alignment differ. Use current ROIs, then measure again.",
                    new Color(150, 60, 30));
            return;
        }
        final ImageInputSummary latest = ImageInputSummary.from(current);
        final String channelDifference = displayedResultJob.selection().channels().equals(current.selection().channels()) ? ""
                : "\nCaptured channels: " + captured.channelMapping() + "\nCurrent channels: " + latest.channelMapping();
        setResultFreshness("Earlier captured results are shown below.\n"
                + "Captured input: " + captured.modeAndRange() + "\n"
                + "Current input: " + latest.modeAndRange() + channelDifference + "\nMeasure again to update.",
                new Color(150, 60, 30));
    }
    private void setResultFreshness(final String message, final Color color) {
        resultFreshness.setText(message);
        resultFreshness.setRows(Math.max(1, message.split("\\n", -1).length));
        resultFreshness.setForeground(color);
        resultFreshness.revalidate();
    }
    private void watchDraftEditor(final Object editor) {
        final JTextField field;
        if (editor instanceof JSpinner.DefaultEditor spinnerEditor) field = spinnerEditor.getTextField();
        else if (editor instanceof DefaultCellEditor cellEditor && cellEditor.getComponent() instanceof JTextField textField) field = textField;
        else return;
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(final DocumentEvent e) { updateResultFreshness(); }
            @Override public void removeUpdate(final DocumentEvent e) { updateResultFreshness(); }
            @Override public void changedUpdate(final DocumentEvent e) { updateResultFreshness(); }
        });
    }
    private static boolean sameMeasurementSetup(final AnalysisJob captured, final AnalysisJob current) {
        return captured.animalId().equals(current.animalId())
                && captured.sectionId().equals(current.sectionId())
                && captured.sourceTitle().equals(current.sourceTitle())
                && captured.source().equals(current.source())
                && captured.sourceContext().equals(current.sourceContext())
                && captured.alignmentRevision() == current.alignmentRevision()
                && captured.roiRevision() == current.roiRevision()
                && captured.alignmentAccepted() == current.alignmentAccepted()
                && captured.selection().equals(current.selection())
                && captured.regions().equals(current.regions())
                && captured.objectsProvided() == current.objectsProvided()
                && captured.objects().equals(current.objects())
                && captured.objectProvenance().equals(current.objectProvenance())
                && captured.zSpacingEvidence().equals(current.zSpacingEvidence())
                && Objects.equals(captured.planeContext(), current.planeContext());
    }
    private void updateModeGuidance() {
        final var selected = (AnalysisSelection.Mode) mode.getSelectedItem();
        final var metadata = base.source().metadata();
        final var issue = AnalysisModeGuidance.newActionIssue(selected, metadata,
                (Integer) firstZ.getValue(), (Integer) lastZ.getValue());
        final String message = restoredHistoricalProjection && selected == AnalysisSelection.Mode.PROJECTION_2D && metadata.slices() > 1
                ? "Historical setup preserved: it records an already-created projection for a multi-Z source, but no projection step. Opened results remain available; choose a valid input mode before a new run."
                : issue.orElse("");
        modeGuidance.setText(message);
        modeGuidance.setForeground(issue.isPresent() ? new Color(150, 60, 30) : UIManager.getColor("Label.foreground"));
        if (message.isBlank()) identityAndCalibration.remove(modeGuidanceRow);
        else if (modeGuidanceRow.getParent() != identityAndCalibration) identityAndCalibration.add(modeGuidanceRow, BorderLayout.CENTER);
        identityAndCalibration.revalidate(); identityAndCalibration.repaint();
        run.setEnabled(worker == null && issue.isEmpty());
    }
    private void refreshRois() {
        try {
            final AnalysisJob current = capture.get();
            if (!current.source().equals(base.source()) || !current.sectionId().equals(base.sectionId())
                    || !current.sourceContext().equals(base.sourceContext()))
                throw new IllegalArgumentException("Source or section changed. Open a new analysis workspace for that input; this setup is retained.");
            // Refresh only geometry, never migrate calibration confirmation or object coordinates to another source.
            final String evidence = base.zSpacingEvidence();
            base = new AnalysisJob(current.schema(), current.jobId(), current.animalId(), current.sectionId(), current.sourceTitle(),
                    current.source(), current.sourceContext(), current.alignmentRevision(), current.roiRevision(), current.alignmentAccepted(),
                    current.selection(), current.regions(), current.objectsProvided(), current.objects(), current.objectProvenance(), evidence, current.planeContext());
            updateScope(); updateMode(); status.setText("Current ROIs captured. Previous results remain separate.");
        } catch (IllegalArgumentException error) { status.setText(error.getMessage()); }
    }
    public AnalysisJob currentJob() {
        if (channels.isEditing() && !channels.getCellEditor().stopCellEditing()) throw new IllegalArgumentException("Finish the channel edit");
        try { firstZ.commitEdit(); lastZ.commitEdit(); frame.commitEdit(); } catch (java.text.ParseException e) { throw new IllegalArgumentException("Check the source Z/T indices", e); }
        return snapshotJob(false);
    }
    private AnalysisJob draftJob() { return snapshotJob(true); }
    private AnalysisJob snapshotJob(final boolean includeDraftEdits) {
        final List<AnalysisSelection.Channel> mapping = new ArrayList<>();
        for (int r = 0; r < channelModel.getRowCount(); r++) {
            final Object enabled = channelCellValue(r, 0, includeDraftEdits);
            final Object channel = channelCellValue(r, 1, includeDraftEdits);
            final Object marker = channelCellValue(r, 2, includeDraftEdits);
            if (Boolean.TRUE.equals(enabled)) mapping.add(new AnalysisSelection.Channel((Integer) channel, String.valueOf(marker)));
        }
        final int first = includeDraftEdits ? draftSpinnerValue(firstZ) : (Integer) firstZ.getValue();
        final int last = mode.getSelectedItem() != AnalysisSelection.Mode.STACK_3D ? first
                : includeDraftEdits ? draftSpinnerValue(lastZ) : (Integer) lastZ.getValue();
        final int currentFrame = includeDraftEdits ? draftSpinnerValue(frame) : (Integer) frame.getValue();
        return new AnalysisJob(AnalysisJob.SCHEMA, UUID.randomUUID().toString(), animal.getText(), base.sectionId(), base.sourceTitle(),
                base.source(), base.sourceContext(), base.alignmentRevision(), base.roiRevision(), base.alignmentAccepted(),
                new AnalysisSelection((AnalysisSelection.Mode) mode.getSelectedItem(), mapping, first, last, currentFrame),
                base.regions(), objectsProvided, objects, objectProvenance,
                verifiedZ.isSelected() ? base.hasVerifiedZSpacing() ? base.zSpacingEvidence() : "User confirmed the displayed source Z spacing against acquisition metadata" : "", base.planeContext());
    }
    private Object channelCellValue(final int row, final int column, final boolean includeDraftEdits) {
        if (includeDraftEdits && channels.isEditing() && channels.getEditingRow() == row
                && channels.getEditingColumn() == column) {
            final Component editor = channels.getEditorComponent();
            if (column == 0 && editor instanceof JCheckBox checkBox) return checkBox.isSelected();
            if (column == 2 && editor instanceof JTextField textField) return textField.getText();
            return channels.getCellEditor().getCellEditorValue();
        }
        return channelModel.getValueAt(row, column);
    }
    private static int draftSpinnerValue(final JSpinner spinner) {
        if (spinner.getEditor() instanceof JSpinner.DefaultEditor editor) {
            try {
                final Object value = editor.getTextField().getFormatter().stringToValue(editor.getTextField().getText());
                if (value instanceof Number number) return number.intValue();
            } catch (java.text.ParseException error) {
                throw new IllegalArgumentException("Check the source Z/T indices", error);
            }
        }
        if (spinner.getValue() instanceof Number number) return number.intValue();
        throw new IllegalArgumentException("Check the source Z/T indices");
    }
    public void restore(final AnalysisJob saved) {
        if (worker != null) throw new IllegalStateException("Cancel the running calculation before opening a setup");
        final AnalysisJob current = capture.get();
        if (!current.source().equals(saved.source()) || !current.sectionId().equals(saved.sectionId()) || !current.sourceContext().equals(saved.sourceContext()))
            throw new IllegalArgumentException("This setup belongs to a different source or section");
        restoring = true;
        base = saved; animal.setText(saved.animalId()); mode.setSelectedItem(saved.selection().mode());
        firstZ.setValue(saved.selection().firstSlice()); lastZ.setValue(saved.selection().lastSlice()); frame.setValue(saved.selection().frame());
        channelModel.setRowCount(0);
        for (final var c : saved.selection().channels()) channelModel.addRow(new Object[]{true, c.sourceChannel(), c.marker()});
        for (int c = 1; c <= saved.source().metadata().channels(); c++) { final int index = c;
            if (saved.selection().channels().stream().noneMatch(channel -> channel.sourceChannel() == index)) channelModel.addRow(new Object[]{false, c, "Signal C" + c});
        }
        objects = saved.objects(); objectsProvided = saved.objectsProvided(); objectProvenance = saved.objectProvenance();
        // Saved exports remain on disk; a previous table must not look like a
        // measurement of this newly installed setup or these reviewed objects.
        lastResult = null; displayedResultJob = null; resultsModel.setRowCount(0);
        map.masks = List.of(); map.selected = -1; map.repaint();
        details.setText("Measure this setup to create current results. Earlier exports remain in their saved folders.");
        tabs.setSelectedIndex(0);
        verifiedZ.setSelected(saved.hasVerifiedZSpacing());
        restoredHistoricalProjection = AnalysisModeGuidance.newActionIssue(saved).isPresent()
                && saved.selection().mode() == AnalysisSelection.Mode.PROJECTION_2D;
        restoring = false;
        updateScope(); updateMode();
        status.setText(restoredHistoricalProjection
                ? "Historical projection setup reopened unchanged. Choose a valid input mode before calculating."
                : isCurrent(saved) ? "Setup reopened. Ready to calculate."
                : "Reopened historical setup · current ROIs/alignment differ. Use current ROIs to recalculate.");
        if (cci != null) cci.refreshPlaneReview();
    }
    public boolean isCurrent(final AnalysisJob job) {
        final AnalysisJob current;
        try { current = capture.get(); } catch (IllegalArgumentException error) { return false; }
        return current.source().equals(job.source()) && current.sectionId().equals(job.sectionId())
                && current.sourceContext().equals(job.sourceContext()) && current.regions().equals(job.regions())
                && current.alignmentRevision() == job.alignmentRevision() && current.alignmentAccepted() == job.alignmentAccepted();
    }
    /** Export the reviewed snapshot through the same exact-mask measurement path as the Input run action. */
    boolean exportReviewedCounts(final AnalysisJob job, final Supplier<Path> chooseFolder) {
        requireCurrentCounts(job);
        final Path folder = chooseFolder.get();
        if (folder == null) return false; // Cancelling must not replace the shared setup or its displayed results.
        requireCurrentCounts(job); // The native folder dialog can stay open while the owning section changes.
        restore(job);
        start(folder);
        if (worker == null) throw new IllegalStateException(status.getText());
        return true;
    }
    private void requireCurrentCounts(final AnalysisJob job) {
        if (closed) throw new IllegalStateException("This analysis workspace is closed");
        if (worker != null) throw new IllegalStateException("Wait for the current measurement or cancel it before exporting another review");
        if (!job.objectsProvided()) throw new IllegalArgumentException("Individual objects were not supplied; cell counts are unmeasured");
        if (job.regions().isEmpty()) throw new IllegalArgumentException("Select a finished anatomical ROI before exporting regional cell counts");
        AnalysisModeGuidance.requireNewActionAllowed(job);
        if (!isCurrent(job) || !currentJob().selection().equals(job.selection()))
            throw new IllegalArgumentException("Input, ROIs or alignment changed. Run prediction again on the current setup.");
    }
    public void start(final Path folder) {
        if (closed || worker != null) return;
        try {
            final AnalysisJob job = currentJob();
            AnalysisModeGuidance.requireNewActionAllowed(job);
            if (!isCurrent(job)) throw new IllegalArgumentException("ROIs or alignment changed. Use current ROIs before starting a new run.");
            final long token = ++generation;
            final AtomicBoolean stop = new AtomicBoolean(); cancellation = stop;
            started = System.nanoTime(); fraction = 0; stage = "Starting";
            setBusy(true); timer.start();
            worker = new SwingWorker<>() {
                @Override protected AnalysisService.Result doInBackground() throws Exception {
                    return service.run(job, folder, stop::get, (label, p) -> SwingUtilities.invokeLater(() -> {
                        if (!closed && generation == token) { stage = label; fraction = p; showProgress(); }
                    }));
                }
                @Override protected void done() {
                    if (worker != this) return;
                    timer.stop(); worker = null;
                    if (closed || generation != token) return;
                    setBusy(false);
                    try {
                        final AnalysisService.Result result = get();
                        if (!isCurrent(job)) {
                            status.setText("Run saved for the captured revision; current ROIs/alignment changed. Previous displayed results retained."); return;
                        }
                        install(result, job); status.setText("Saved: " + result.directory()); fraction = 1; stage = "Complete"; showProgress();
                    } catch (final Exception error) {
                        final Throwable cause = error.getCause() == null ? error : error.getCause();
                        stage = cause instanceof CancellationException || cause instanceof org.atlasalign.plugin.export.ExportCancelledException ? "Cancelled" : "Failed";
                        status.setText(cause.getMessage()); showProgress();
                    }
                }
            };
            worker.execute();
        } catch (RuntimeException error) { status.setText(error.getMessage()); }
    }
    public void cancelCalculation() { if (cancellation != null && worker != null) { cancellation.set(true); stage = "Cancelling"; showProgress(); } }
    private void setBusy(final boolean busy) { run.setEnabled(!busy); cancel.setEnabled(busy); for (final var c : editControls) c.setEnabled(!busy); if (!busy) updateMode(); }
    private void showProgress() {
        progress.setValue((int) Math.round(fraction * 100));
        progress.setString(String.format(java.util.Locale.ROOT, "%s · %d%% · %.1f s", stage, progress.getValue(), (System.nanoTime() - started) / 1e9));
    }
    public void install(final AnalysisService.Result result, final AnalysisJob capturedJob) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(capturedJob, "capturedJob");
        lastResult = result; displayedResultJob = capturedJob; resultsModel.setRowCount(0);
        final boolean stack = result.masks().get(0).masks().size() > 1;
        results.getColumnModel().getColumn(2).setHeaderValue(stack ? "Voxels" : "Pixels");
        results.getColumnModel().getColumn(4).setHeaderValue(stack ? "Volume mm³" : "Area mm²");
        results.getColumnModel().getColumn(5).setHeaderValue(stack ? "Objects/mm³" : "Objects/mm²");
        results.getTableHeader().repaint();
        for (final var r : result.regions()) resultsModel.addRow(new Object[]{r.regionName(), r.side(), r.sampleCount(), r.objectCount() == null ? "Not measured" : r.objectCount(),
                stack ? r.volumeMm3() : r.areaMm2(), stack ? r.objectsPerMm3() : r.objectsPerMm2(), r.measurementStatus().replace('_', ' ').toLowerCase(java.util.Locale.ROOT)});
        map.masks = result.masks(); map.selected = -1; map.repaint();
        details.setText("Saved exact masks, input stack, setup and CSV tables.\n" + String.join("\n", result.warnings()));
        updateResultFreshness();
        tabs.setSelectedIndex(1);
    }
    public void refreshPlaneReview() { if (cci != null) cci.refreshPlaneReview(); }
    public boolean busy() { return worker != null; }
    public AnalysisService.Result lastResult() { return lastResult; }
    private Path choose(final boolean directory, final boolean saving) {
        final JFileChooser chooser = new JFileChooser(); chooser.setFileSelectionMode(directory ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
        if (saving) chooser.setSelectedFile(new java.io.File("setup.atlasalign-analysis.json"));
        final int choice = saving ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (choice != JFileChooser.APPROVE_OPTION) return null;
        final Path path = chooser.getSelectedFile().toPath();
        if (saving && Files.exists(path) && JOptionPane.showConfirmDialog(this, "Replace the selected analysis setup?", "Existing file", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return null;
        return path;
    }
    private void chooseSave() { try { final AnalysisJob job = currentJob(); final Path path = choose(false, true); if (path != null) { new AnalysisJobStore().save(path, job); status.setText("Setup saved: " + path); } } catch (Exception e) { status.setText(e.getMessage()); } }
    private void chooseOpen() { try { final Path path = choose(false, false); if (path != null) restore(new AnalysisJobStore().load(path)); } catch (Exception e) { status.setText(e.getMessage()); } }
    private void chooseObjects() {
        try {
            final Path path = choose(false, false); if (path == null) return;
            importObjectCentres(path);
        } catch (Exception e) { status.setText(e.getMessage()); }
    }
    void importObjectCentres(final Path path) throws java.io.IOException {
        // Parse and validate the complete file before replacing the current object input.
        final AnalysisJob target = currentJob();
        final List<org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre> imported = ObjectCentreCsv.read(path, target);
        objects = imported; objectsProvided = true;
        objectProvenance = path.toAbsolutePath() + "; source identity is not embedded in this CSV; coordinates checked against current source bounds and Z range";
        updateScope();
    }
    @Override public void close() {
        closed = true; generation++; cancelCalculation(); timer.stop();
        if (detection != null) detection.close();
        if (cells != null) cells.close();
        if (cci != null) cci.close();
    }

    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        WidthTrackingPanel() { super(new BorderLayout(8, 8)); }
        public Dimension getPreferredScrollableViewportSize() { return new Dimension(700, 460); }
        public int getScrollableUnitIncrement(final java.awt.Rectangle r, final int orientation, final int direction) { return 24; }
        public int getScrollableBlockIncrement(final java.awt.Rectangle r, final int orientation, final int direction) { return Math.max(24, r.height - 30); }
        public boolean getScrollableTracksViewportWidth() { return true; }
        public boolean getScrollableTracksViewportHeight() { return false; }
    }
    private static final class MaskMap extends JPanel {
        private List<RegionalMeasurements.Region> masks = List.of(); private int selected = -1;
        MaskMap() { setPreferredSize(new Dimension(650, 240)); setBackground(new Color(25, 28, 34)); }
        @Override protected void paintComponent(final Graphics graphics) {
            super.paintComponent(graphics);
            graphics.setColor(Color.WHITE); graphics.drawString("Exact ROI mask map · first selected Z · select a row to highlight its region", 12, 20);
            if (masks.isEmpty()) return;
            final var bounds = masks.get(0).bounds();
            final double scale = Math.min((getWidth() - 24.0) / bounds.width(), (getHeight() - 40.0) / bounds.height());
            if (scale <= 0) return;
            final int w = Math.max(1, (int) Math.round(bounds.width() * scale)), h = Math.max(1, (int) Math.round(bounds.height() * scale));
            final java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int r = 0; r < masks.size(); r++) {
                if (selected >= 0 && r != selected) continue;
                final var mask = masks.get(r).masks().get(0);
                final int rgb = Color.HSBtoRGB((r * .19f) % 1f, .55f, .95f) | 0xff000000;
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                    final int sx = Math.min(bounds.width() - 1, (int) ((x + .5) / scale));
                    final int sy = Math.min(bounds.height() - 1, (int) ((y + .5) / scale));
                    if (mask.get(sy * bounds.width() + sx)) image.setRGB(x, y, rgb);
                }
            }
            graphics.drawImage(image, 12, 30, null);
        }
    }
}
