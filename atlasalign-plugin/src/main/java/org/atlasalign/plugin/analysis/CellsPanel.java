package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.io.RoiEncoder;
import ij.measure.Calibration;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.event.ListSelectionEvent;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableModel;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.plugin.analysis.CellsWorkflow.Decision;
import org.atlasalign.plugin.analysis.CellsWorkflow.Edit;
import org.atlasalign.plugin.analysis.CellsWorkflow.Example;
import org.atlasalign.plugin.analysis.CellsWorkflow.Profile;

/** Local, reviewer-controlled cell detector training and use workflow. */
public final class CellsPanel extends JPanel implements AutoCloseable {
    private enum DimensionMode {
        PLANE("Single plane · 2D", false), STACK("True Z stack · 3D", true);
        private final String label;
        private final boolean threeD;
        DimensionMode(final String label, final boolean threeD) { this.label = label; this.threeD = threeD; }
        @Override public String toString() { return label; }
    }

    private record ImageChoice(ImagePlus image, int id, String label) {
        @Override public String toString() { return label; }
    }
    private record ChannelChoice(int channel, String label) {
        @Override public String toString() { return "C" + channel + " · " + label; }
    }
    private record BatchItem(ImagePlus image, int id, int row, AnalysisJob job, Roi roi,
            CellsEngine.Settings settings, boolean threeD, String issue) { }
    private record AddedCandidate(CellsEngine.Candidate candidate, Example example) { }
    private record PreviewKey(ImagePlus image, int channel, int z, int frame) { }
    private record RoiSnapshot(byte[] encoded, int c, int z, int t) {
        private RoiSnapshot { encoded = encoded == null ? null : encoded.clone(); }
    }
    private record BatchOutcome(int modelRow, String status, String detail) { }
    @FunctionalInterface private interface Work<T> { T run(BooleanSupplierCancelled cancelled) throws Exception; }
    @FunctionalInterface private interface BooleanSupplierCancelled { boolean get(); }
    @FunctionalInterface interface PathSelection { Path choose(boolean directory, boolean saving, String title); }

    private final ImagePlus initialImage;
    private final Supplier<AnalysisJob> capture;
    private final Predicate<AnalysisJob> current;
    private final CellsWorkflow workflow;
    private final PathSelection pathSelection;
    private final JTabbedPane pages = new JTabbedPane();
    private final JComboBox<ImageChoice> fieldPicker = new JComboBox<>();
    private final JComboBox<ChannelChoice> markerChannel = new JComboBox<>();
    private final JComboBox<ChannelChoice> nuclearChannel = new JComboBox<>();
    private final JComboBox<DimensionMode> dimension = new JComboBox<>(DimensionMode.values());
    private final JSpinner firstZ = new JSpinner(new SpinnerNumberModel(1, 1, 1, 1));
    private final JSpinner lastZ = new JSpinner(new SpinnerNumberModel(1, 1, 1, 1));
    private final JSpinner shownZ = new JSpinner(new SpinnerNumberModel(1, 1, 1, 1));
    private final JSpinner frame = new JSpinner(new SpinnerNumberModel(1, 1, 1, 1));
    private final JSpinner minDiameter = new JSpinner(new SpinnerNumberModel(2.0, .1, 500.0, .5));
    private final JSpinner maxDiameter = new JSpinner(new SpinnerNumberModel(15.0, .2, 1000.0, .5));
    private final JTextField detectorName = field("cellsDetectorName", "New detector");
    private final JTextField markerName = field("cellsMarkerName", "Marker");
    private final JLabel sourceSummary = new JLabel();
    private final JLabel status = new JLabel("Open a field, check the channel and Z settings, then preview cells.");
    private final JProgressBar progress = new JProgressBar();
    private final JButton cancel = button("Cancel", "cellsCancel");
    private final JButton addField = button("Add open image as field…", "cellsAddTrainingField");
    private final JButton removeField = button("Remove field", "cellsRemoveTrainingField");
    private final JButton openResultsFolder = button("Open results folder", "cellsOpenResultsFolder", this::openResultsFolder);
    private final CellsCanvas trainingCanvas = new CellsCanvas();
    private final CellsCanvas runCanvas = new CellsCanvas();
    private final JToggleButton addMissingTool = new JToggleButton("Add missing cell");
    private final JToggleButton paintTool = new JToggleButton("Paint body");
    private final JToggleButton eraseTool = new JToggleButton("Erase body");
    private final JToggleButton selectTool = new JToggleButton("Select candidates", true);
    private final JCheckBox skipBody = new JCheckBox("Skip unreliable body mask; keep this count");
    private final JLabel trainingCounts = new JLabel("No labeled examples yet");
    private final JLabel runCounts = new JLabel("No preview loaded");
    private final JComboBox<Profile> profilePicker = new JComboBox<>();
    private final JPanel measurementChannelsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    private final DefaultTableModel trainingTableModel = candidateModel();
    private final DefaultTableModel runTableModel = candidateModel();
    private final JTable trainingTable = table(trainingTableModel, "cellsTrainingCandidates");
    private final JTable runTable = table(runTableModel, "cellsRunCandidates");
    private final JScrollPane runCandidatesScroll = new JScrollPane(runTable);
    private final JToggleButton runCandidatesToggle = new JToggleButton("Show candidates");
    private final DefaultTableModel batchTableModel = new DefaultTableModel(
            new Object[]{"Run", "Open image", "Dimensions", "Status", "Output / issue"}, 0) {
        @Override public Class<?> getColumnClass(final int column) { return column == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(final int row, final int column) { return column == 0; }
    };
    private final JTable batchTable = new JTable(batchTableModel);
    private final List<ImageChoice> fields = new ArrayList<>();
    private final List<Profile> profiles = new ArrayList<>();
    private final List<Example> examples = new ArrayList<>();
    private final List<CellsEngine.Candidate> trainingCandidates = new ArrayList<>();
    private final List<CellsEngine.Candidate> runCandidates = new ArrayList<>();
    private final Set<Integer> reviewerAddedRunIds = new LinkedHashSet<>();
    private final Map<Integer, EditState> trainingEdits = new LinkedHashMap<>();
    private final Map<Integer, EditState> runEdits = new LinkedHashMap<>();
    private final Map<PreviewKey, BufferedImage> previewCache = new LinkedHashMap<>(6, .75f, true) {
        @Override protected boolean removeEldestEntry(final Map.Entry<PreviewKey, BufferedImage> eldest) { return size() > 5; }
    };
    private final Map<ImagePlus, Integer> imageIds = new IdentityHashMap<>();
    private final Map<ImagePlus, BatchStatus> batchStatuses = new IdentityHashMap<>();
    private SwingWorker<?, ?> operationWorker;
    private SwingWorker<BufferedImage, Void> previewWorker;
    private AtomicBoolean cancellation;
    private AtomicBoolean previewCancellation;
    private long generation;
    private boolean operationCancellable = true;
    private boolean closed, loadingProfiles, loadingFields, changingImages, updatingSkipBody;
    private Profile trainingBaseProfile;
    private Profile currentProfile;
    private CellsEngine.Model draftModel;
    private boolean savedPreviewFresh;
    private ImagePlus savedPreviewImage;
    private CellsEngine.Settings savedPreviewSettings;
    private Profile savedPreviewProfile;
    private AnalysisJob savedPreviewJob;
    private RoiSnapshot savedPreviewRoi;
    private int selectedTrainingId = -1;
    private int selectedRunId = -1;
    private int previewChannel = 1;
    private String previousTab = "Train a detector";
    private Path lastAnalysisOutput;
    private List<JCheckBox> currentMeasurementChannels = new ArrayList<>();

    private record BatchStatus(boolean selected, String status, String detail) { }

    public CellsPanel(final ImagePlus image, final Supplier<AnalysisJob> capture,
            final Predicate<AnalysisJob> current, final CellsWorkflow workflow) {
        this(image, capture, current, workflow, null);
    }

    CellsPanel(final ImagePlus image, final Supplier<AnalysisJob> capture,
            final Predicate<AnalysisJob> current, final CellsWorkflow workflow,
            final PathSelection pathSelection) {
        super(new BorderLayout(8, 8));
        this.initialImage = Objects.requireNonNull(image, "image");
        this.capture = Objects.requireNonNull(capture, "capture");
        this.current = Objects.requireNonNull(current, "current");
        this.workflow = Objects.requireNonNull(workflow, "workflow");
        this.pathSelection = pathSelection;
        setName("cellsWorkflowPanel");
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        buildImageFields();
        buildLayout();
        configureInteractions();
        installInitialImage();
        refreshProfiles();
        refreshOpenFields();
        refreshPreview();
    }

    private void buildLayout() {
        final JPanel title = new JPanel(new BorderLayout(8, 3));
        final JLabel heading = new JLabel("Cells & markers");
        heading.setFont(heading.getFont().deriveFont(java.awt.Font.BOLD, 19f));
        title.add(heading, BorderLayout.WEST);
        title.add(sourceSummary, BorderLayout.SOUTH);
        add(title, BorderLayout.NORTH);

        final JPanel commonSettings = new JPanel(new BorderLayout(6, 4));
        commonSettings.setBorder(BorderFactory.createTitledBorder("Image settings"));
        commonSettings.setName("cellsSharedSettings");
        final JPanel essentialSettings = new JPanel(new GridLayout(2, 6, 6, 4));
        essentialSettings.add(new JLabel("Training field")); essentialSettings.add(fieldPicker);
        essentialSettings.add(new JLabel("Marker channel")); essentialSettings.add(markerChannel);
        essentialSettings.add(new JLabel("Nuclear channel")); essentialSettings.add(nuclearChannel);
        essentialSettings.add(new JLabel("Input dimensionality")); essentialSettings.add(dimension);
        essentialSettings.add(new JLabel("Z range · first / last"));
        final JPanel zRange = new JPanel(new GridLayout(1, 2, 4, 0)); zRange.add(firstZ); zRange.add(lastZ); essentialSettings.add(zRange);
        essentialSettings.add(new JLabel("Preview plane")); essentialSettings.add(shownZ);
        final JPanel advancedSettings = new JPanel(new GridLayout(1, 6, 6, 4));
        advancedSettings.setName("cellsAdvancedSettings");
        advancedSettings.add(addField); advancedSettings.add(removeField);
        advancedSettings.add(new JLabel("Frame")); advancedSettings.add(frame);
        advancedSettings.add(new JLabel("Cell diameter · µm"));
        final JPanel diameter = new JPanel(new GridLayout(1, 2, 4, 0)); diameter.add(minDiameter); diameter.add(maxDiameter); advancedSettings.add(diameter);
        advancedSettings.setVisible(false);
        final JToggleButton advancedSettingsToggle = new JToggleButton("More image settings");
        advancedSettingsToggle.setName("cellsAdvancedSettingsToggle");
        advancedSettingsToggle.addActionListener(event -> {
            advancedSettings.setVisible(advancedSettingsToggle.isSelected());
            advancedSettingsToggle.setText(advancedSettingsToggle.isSelected() ? "Fewer image settings" : "More image settings");
            commonSettings.revalidate(); commonSettings.repaint();
        });
        final JPanel settingsStack = new JPanel();
        settingsStack.setLayout(new javax.swing.BoxLayout(settingsStack, javax.swing.BoxLayout.Y_AXIS));
        settingsStack.add(essentialSettings); settingsStack.add(advancedSettingsToggle); settingsStack.add(advancedSettings);
        commonSettings.add(settingsStack, BorderLayout.CENTER);

        final JPanel trainPage = buildTrainingPage();
        final JPanel usePage = buildUsePage();
        pages.setName("cellsPages");
        pages.addTab("Train a detector", trainPage);
        pages.addTab("Use saved detector", usePage);
        pages.setSelectedIndex(1);

        final JPanel center = new JPanel(new BorderLayout(8, 8));
        final JPanel shared = new JPanel(new BorderLayout(6, 5));
        shared.add(commonSettings, BorderLayout.NORTH);
        final JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 1));
        tools.setBorder(BorderFactory.createTitledBorder("Review tools · selected candidate only"));
        tools.add(selectTool); tools.add(addMissingTool); tools.add(paintTool); tools.add(eraseTool); tools.add(skipBody);
        shared.add(tools, BorderLayout.SOUTH);
        center.add(shared, BorderLayout.NORTH);
        center.add(pages, BorderLayout.CENTER);
        add(center, BorderLayout.CENTER);

        progress.setName("cellsProgress"); progress.setStringPainted(true); progress.setString("Ready");
        cancel.setEnabled(false);
        final JPanel footer = new JPanel(new BorderLayout(8, 4));
        footer.add(progress, BorderLayout.NORTH);
        footer.add(status, BorderLayout.CENTER);
        footer.add(cancel, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
    }

    private JPanel buildTrainingPage() {
        final JPanel page = new JPanel(new BorderLayout(8, 8));
        final JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        top.add(button("Find candidates in this field", "cellsFindTrainingCandidates", this::findTrainingCandidates));
        top.add(button("Fit and preview detector", "cellsPreviewTrainingDetector", this::previewTrainingDetector));
        top.add(new JLabel("Training examples are explicit labels; model scores never change a label."));
        page.add(top, BorderLayout.NORTH);

        trainingCanvas.setListener(new CellsCanvas.Listener() {
            public void selected(final int id) { selectCandidate(true, id); }
            public void addMissing(final double x, final double y, final int z) { CellsPanel.this.addMissing(true, x, y, z); }
            public void paintBody(final int id, final double x, final double y, final int z, final boolean erase) { CellsPanel.this.paintBody(true, id, x, y, z, erase); }
        });
        trainingCanvas.setMinimumSize(new Dimension(360, 260));
        final JScrollPane candidates = new JScrollPane(trainingTable);
        candidates.setPreferredSize(new Dimension(620, 150));
        candidates.setMinimumSize(new Dimension(340, 110));
        final JSplitPane visualAndList = new JSplitPane(JSplitPane.VERTICAL_SPLIT, trainingCanvas, candidates);
        visualAndList.setResizeWeight(1.0); visualAndList.setDividerLocation(.76); visualAndList.setBorder(null);
        visualAndList.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean positioned;
            @Override public void componentResized(final java.awt.event.ComponentEvent event) {
                if (!positioned && visualAndList.getHeight() > 0) {
                    positioned = true;
                    visualAndList.setDividerLocation(visualAndList.getHeight() - candidates.getPreferredSize().height
                            - visualAndList.getDividerSize());
                }
            }
        });
        final JPanel left = new JPanel(new BorderLayout(6, 6));
        left.setMinimumSize(new Dimension(360, 280));
        left.setPreferredSize(new Dimension(740, 450));
        left.add(visualAndList, BorderLayout.CENTER);

        final JPanel right = new JPanel();
        right.setLayout(new javax.swing.BoxLayout(right, javax.swing.BoxLayout.Y_AXIS));
        right.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        final JPanel decisions = new JPanel(new GridLayout(0, 1, 5, 5));
        decisions.setBorder(BorderFactory.createTitledBorder("Review this candidate"));
        decisions.add(button("Cell", "cellsAccept", () -> decide(true, Decision.CELL)));
        decisions.add(button("Reject", "cellsReject", () -> decide(true, Decision.REJECT)));
        decisions.add(button("Unsure", "cellsUnsure", () -> decide(true, Decision.UNSURE)));
        decisions.add(button("Clear body edits", "cellsClearBody", () -> clearSelectedBody(true)));
        decisions.add(trainingCounts);
        keepPreferredHeight(decisions);
        right.add(decisions);
        right.add(javax.swing.Box.createVerticalStrut(8));

        final JPanel save = new JPanel();
        save.setLayout(new javax.swing.BoxLayout(save, javax.swing.BoxLayout.Y_AXIS));
        save.setBorder(BorderFactory.createTitledBorder("Save this detector locally"));
        addPreferredRow(save, labelled("Detector name", detectorName));
        addPreferredRow(save, labelled("Marker", markerName));
        final JLabel multiFieldGuidance = new JLabel("<html>For multi-field training, match marker,<br>channel roles, scale and 2D / 3D setup.</html>");
        multiFieldGuidance.setName("cellsTrainingCompatibilityInfo");
        multiFieldGuidance.setToolTipText("Training examples from different acquisitions can use different physical-size and signal features.");
        addPreferredRow(save, multiFieldGuidance);
        addPreferredRow(save, button("Save training examples…", "cellsSaveExamples", this::saveExamples));
        addPreferredRow(save, button("Resume training examples…", "cellsResumeExamples", this::resumeExamples));
        addPreferredRow(save, button("Save detector as new version", "cellsSaveDetector", this::saveDetector));
        keepPreferredHeight(save);
        right.add(save);

        final JScrollPane rightControls = new JScrollPane(right);
        rightControls.setName("cellsTrainingControlsScroll");
        rightControls.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        rightControls.getVerticalScrollBar().setUnitIncrement(16);
        rightControls.setMinimumSize(new Dimension(250, 280));
        rightControls.setPreferredSize(new Dimension(280, 450));

        final JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, rightControls);
        split.setResizeWeight(1.0); split.setDividerLocation(.72); split.setBorder(null);
        split.setMinimumSize(new Dimension(640, 280));
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean positioned;
            @Override public void componentResized(final java.awt.event.ComponentEvent event) {
                if (!positioned && split.getWidth() > 0) {
                    positioned = true;
                    split.setDividerLocation(split.getWidth() - rightControls.getPreferredSize().width
                            - split.getDividerSize());
                }
            }
        });
        page.add(split, BorderLayout.CENTER);
        return page;
    }

    private JPanel buildUsePage() {
        final JPanel page = new JPanel(new BorderLayout(8, 8));
        final JPanel top = new JPanel(new BorderLayout(8, 4));
        final JPanel profileRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 2));
        profilePicker.setName("cellsProfilePicker");
        profilePicker.setRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(final JList<?> list, final Object value,
                    final int index, final boolean selected, final boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof Profile profile) setText(profileLabel(profile));
                return this;
            }
        });
        profileRow.add(new JLabel("Saved detector")); profileRow.add(profilePicker);
        profileRow.add(button("Refresh", "cellsRefreshProfiles", this::refreshProfiles));
        profileRow.add(button("Import…", "cellsImportDetector", this::importDetector));
        profileRow.add(button("Export…", "cellsExportDetector", this::exportDetector));
        top.add(profileRow, BorderLayout.NORTH);
        top.add(labelled("Extra measurement channels · marker and nuclear channels are always included", measurementChannelsPanel), BorderLayout.SOUTH);
        page.add(top, BorderLayout.NORTH);

        runCanvas.setListener(new CellsCanvas.Listener() {
            public void selected(final int id) { selectCandidate(false, id); }
            public void addMissing(final double x, final double y, final int z) { CellsPanel.this.addMissing(false, x, y, z); }
            public void paintBody(final int id, final double x, final double y, final int z, final boolean erase) { CellsPanel.this.paintBody(false, id, x, y, z, erase); }
        });
        runCanvas.setName("cellsRunCanvas");
        final JPanel single = new JPanel(new BorderLayout(6, 6));
        final JPanel runActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 2));
        runActions.add(button("Preview detector", "cellsPreviewSavedDetector", this::previewSavedDetector));
        runActions.add(button("Analyse this image", "cellsAnalyseCurrent", this::analyseCurrent));
        openResultsFolder.setEnabled(false);
        runActions.add(openResultsFolder);
        runActions.add(button("Improve detector…", "cellsImproveDetector", this::improveDetector));
        single.add(runActions, BorderLayout.NORTH);
        runCanvas.setMinimumSize(new Dimension(360, 260));
        final JPanel left = new JPanel(new BorderLayout(6, 6));
        left.setMinimumSize(new Dimension(360, 280)); left.setPreferredSize(new Dimension(740, 450)); left.add(runCanvas, BorderLayout.CENTER);
        final JPanel reviewActions = new JPanel();
        reviewActions.setLayout(new javax.swing.BoxLayout(reviewActions, javax.swing.BoxLayout.Y_AXIS));
        reviewActions.setBorder(BorderFactory.createTitledBorder("Optional review and body mask"));
        addPreferredRow(reviewActions, button("Accept", "cellsRunAccept", () -> decide(false, Decision.CELL)));
        addPreferredRow(reviewActions, button("Reject", "cellsRunReject", () -> decide(false, Decision.REJECT)));
        addPreferredRow(reviewActions, button("Unsure", "cellsRunUnsure", () -> decide(false, Decision.UNSURE)));
        addPreferredRow(reviewActions, button("Clear body edits", "cellsRunClearBody", () -> clearSelectedBody(false)));
        runCounts.setName("cellsRunCounts");
        addPreferredRow(reviewActions, runCounts);
        keepPreferredHeight(reviewActions);
        final JScrollPane reviewControls = new JScrollPane(reviewActions);
        reviewControls.setName("cellsRunControlsScroll");
        reviewControls.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        reviewControls.getVerticalScrollBar().setUnitIncrement(16);
        reviewControls.setMinimumSize(new Dimension(250, 280));
        reviewControls.setPreferredSize(new Dimension(280, 450));
        final JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, reviewControls);
        split.setResizeWeight(1.0); split.setDividerLocation(.72); split.setBorder(null);
        split.setMinimumSize(new Dimension(640, 280));
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean positioned;
            @Override public void componentResized(final java.awt.event.ComponentEvent event) {
                if (!positioned && split.getWidth() > 0) {
                    positioned = true;
                    split.setDividerLocation(split.getWidth() - reviewControls.getPreferredSize().width
                            - split.getDividerSize());
                }
            }
        });
        single.add(split, BorderLayout.CENTER);

        runCandidatesToggle.setName("cellsToggleRunCandidates");
        runCandidatesToggle.setToolTipText("Show the saved detector's candidate rows. Select a row to review it with the keyboard or the buttons beside the preview.");
        runTable.getAccessibleContext().setAccessibleName("Saved detector candidates");
        runTable.getAccessibleContext().setAccessibleDescription("Select a candidate row, then choose Accept, Reject or Unsure to add a review label.");
        runCandidatesScroll.setName("cellsRunCandidatesScroll");
        runCandidatesScroll.setPreferredSize(new Dimension(740, 150));
        runCandidatesScroll.setMinimumSize(new Dimension(340, 110));
        runCandidatesScroll.setVisible(false);
        final JPanel candidateSection = new JPanel(new BorderLayout(4, 3));
        final JPanel candidateHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        candidateHeader.add(runCandidatesToggle);
        candidateHeader.add(new JLabel(" Select a row to review a suggestion."));
        candidateSection.add(candidateHeader, BorderLayout.NORTH);
        candidateSection.add(runCandidatesScroll, BorderLayout.CENTER);
        runCandidatesToggle.addActionListener(event -> {
            runCandidatesScroll.setVisible(runCandidatesToggle.isSelected());
            updateRunCandidatesToggleText();
            candidateSection.revalidate(); candidateSection.repaint(); single.revalidate(); single.repaint();
            if (runCandidatesToggle.isSelected() && runTable.getSelectedRow() >= 0)
                runTable.scrollRectToVisible(runTable.getCellRect(runTable.getSelectedRow(), 0, true));
        });
        single.add(candidateSection, BorderLayout.SOUTH);

        final JTabbedPane runModes = new JTabbedPane();
        runModes.addTab("Preview one image", single);
        runModes.addTab("Batch open images", buildBatchPage());
        page.add(runModes, BorderLayout.CENTER);
        return page;
    }

    private JPanel buildBatchPage() {
        final JPanel batch = new JPanel(new BorderLayout(8, 8));
        final JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 2));
        actions.add(button("Refresh open images", "cellsRefreshOpenImages", this::refreshOpenFields));
        actions.add(button("Run selected images", "cellsBatchRun", this::runBatch));
        actions.add(new JLabel("Each image gets its own output folder. Failed rows remain visible and can be selected again."));
        batch.add(actions, BorderLayout.NORTH);
        batchTable.setName("cellsBatchImages"); batchTable.setRowHeight(23);
        batchTable.getColumnModel().getColumn(0).setMaxWidth(55);
        batchTable.getColumnModel().getColumn(1).setPreferredWidth(220);
        batchTable.getColumnModel().getColumn(2).setPreferredWidth(125);
        batchTable.getColumnModel().getColumn(3).setPreferredWidth(105);
        batchTable.getColumnModel().getColumn(4).setPreferredWidth(360);
        batchTableModel.addTableModelListener(event -> {
            if (event.getColumn() != 0 || event.getFirstRow() < 0 || event.getFirstRow() >= batchTableModel.getRowCount()) return;
            final Object value = batchTableModel.getValueAt(event.getFirstRow(), 1);
            if (value instanceof ImageCell cell) {
                final BatchStatus old = batchStatuses.get(cell.image());
                batchStatuses.put(cell.image(), new BatchStatus(Boolean.TRUE.equals(batchTableModel.getValueAt(event.getFirstRow(), 0)),
                        old == null ? "Ready" : old.status(), old == null ? "" : old.detail()));
            }
        });
        batch.add(new JScrollPane(batchTable), BorderLayout.CENTER);
        batch.add(text("Compatible profiles can run over several open Fiji images. One incompatible or failed image is recorded without stopping the remaining selected images."), BorderLayout.SOUTH);
        return batch;
    }

    private void buildImageFields() {
        fieldPicker.setName("cellsTrainingField");
        markerChannel.setName("cellsMarkerChannel"); nuclearChannel.setName("cellsNuclearChannel");
        dimension.setName("cellsDimension"); firstZ.setName("cellsFirstZ"); lastZ.setName("cellsLastZ");
        shownZ.setName("cellsPreviewZ"); frame.setName("cellsFrame");
        minDiameter.setName("cellsMinDiameter"); maxDiameter.setName("cellsMaxDiameter");
        addField.setEnabled(false); removeField.setEnabled(false);
        addMissingTool.setName("cellsAddMissingTool"); paintTool.setName("cellsPaintTool"); eraseTool.setName("cellsEraseTool"); skipBody.setName("cellsSkipBody");
        selectTool.setName("cellsSelectTool");
        final ButtonGroup tools = new ButtonGroup(); tools.add(selectTool); tools.add(addMissingTool); tools.add(paintTool); tools.add(eraseTool);
        skipBody.setEnabled(false);
        final var markerEditor = markerChannel;
        markerEditor.setMaximumRowCount(16); nuclearChannel.setMaximumRowCount(16);
        profilePicker.setMaximumRowCount(16);
    }

    private void configureInteractions() {
        fieldPicker.addActionListener(e -> { if (!loadingFields && !changingImages) selectField(); });
        addField.addActionListener(e -> chooseTrainingField()); removeField.addActionListener(e -> removeTrainingField());
        markerChannel.addActionListener(e -> {
            if (markerName.getText().isBlank() || "Marker".equals(markerName.getText())) markerName.setText(channelLabel(selectedImage(), selectedChannel(markerChannel, 1)));
            inputChanged();
        });
        nuclearChannel.addActionListener(e -> inputChanged());
        dimension.addActionListener(e -> { updateZControls(); inputChanged(); });
        firstZ.addChangeListener(e -> { updateZControls(); inputChanged(); });
        lastZ.addChangeListener(e -> inputChanged()); shownZ.addChangeListener(e -> refreshPreview()); frame.addChangeListener(e -> refreshPreview());
        minDiameter.addChangeListener(e -> inputChanged()); maxDiameter.addChangeListener(e -> inputChanged());
        profilePicker.addActionListener(e -> { if (!loadingProfiles) selectProfile(); });
        pages.addChangeListener(e -> { updateSceneForSelectedPage(); if (pages.getSelectedIndex() == 1) refreshOpenFields(); });
        cancel.addActionListener(e -> cancelWork());
        skipBody.addActionListener(e -> updateSkipBody());
        for (final CellsCanvas canvas : List.of(trainingCanvas, runCanvas)) {
            canvas.addMouseWheelListener(event -> {
                if (!shownZ.isEnabled() || number(lastZ) <= number(firstZ)) return;
                final int next = Math.max(number(firstZ), Math.min(number(lastZ), number(shownZ) + event.getWheelRotation()));
                shownZ.setValue(next);
                event.consume();
            });
        }
        selectTool.addActionListener(e -> setCanvasTool(CellsCanvas.Tool.SELECT));
        addMissingTool.addActionListener(e -> setCanvasTool(CellsCanvas.Tool.ADD));
        paintTool.addActionListener(e -> setCanvasTool(CellsCanvas.Tool.PAINT));
        eraseTool.addActionListener(e -> setCanvasTool(CellsCanvas.Tool.ERASE));
        trainingCanvas.setTool(CellsCanvas.Tool.SELECT); runCanvas.setTool(CellsCanvas.Tool.SELECT);
        trainAndRunTableSelection(trainingTable, true); trainAndRunTableSelection(runTable, false);
        trainingTable.getSelectionModel().addListSelectionListener(e -> tableSelection(e, true));
        runTable.getSelectionModel().addListSelectionListener(e -> tableSelection(e, false));
        progress.setIndeterminate(false); progress.setString("Ready");
    }

    private void installInitialImage() {
        addImageField(initialImage, true);
        rebuildChannels(initialImage);
        final AnalysisJob job = currentJobOrNull();
        if (job != null) {
            final AnalysisSelection selection = job.selection();
            dimension.setSelectedItem(selection.mode() == AnalysisSelection.Mode.STACK_3D ? DimensionMode.STACK : DimensionMode.PLANE);
            firstZ.setValue(selection.firstSlice()); lastZ.setValue(selection.lastSlice()); shownZ.setValue(selection.firstSlice()); frame.setValue(selection.frame());
            if (!selection.channels().isEmpty()) setChannel(markerChannel, selection.channels().get(0).sourceChannel());
            if (selection.channels().size() > 1) setChannel(nuclearChannel, selection.channels().get(1).sourceChannel());
        } else {
            dimension.setSelectedItem(initialImage.getNSlices() > 1 ? DimensionMode.STACK : DimensionMode.PLANE);
            firstZ.setValue(1); lastZ.setValue(initialImage.getNSlices()); shownZ.setValue(initialImage.getZ()); frame.setValue(initialImage.getT());
        }
        updateZControls(); updateSourceSummary(); rebuildMeasurementChannels();
        if (markerName.getText().isBlank() || "Marker".equals(markerName.getText())) markerName.setText(channelLabel(initialImage, selectedChannel(markerChannel, 1)));
        setCanvasSource(initialImage); setCanvasScenes();
    }

    /** Recheck a newly selected AtlasAlign section before a detector preview can be reused. */
    public void refreshSharedInput() {
        if (closed) return;
        savedPreviewFresh = false; savedPreviewRoi = null;
        updateSourceSummary();
        status.setText("AtlasAlign input refreshed. Preview the detector again before analysing this section.");
    }

    private void addImageField(final ImagePlus image, final boolean makeSelected) {
        if (image == null || fields.stream().anyMatch(choice -> choice.image() == image)) return;
        final int id = imageIds.computeIfAbsent(image, ignored -> nextImageId());
        final String label = safeTitle(image) + " · " + image.getWidth() + "×" + image.getHeight() + "×" + image.getNSlices();
        final ImageChoice choice = new ImageChoice(image, id, label);
        fields.add(choice);
        final boolean wasLoading = loadingFields; loadingFields = true;
        fieldPicker.addItem(choice);
        if (makeSelected) fieldPicker.setSelectedItem(choice);
        loadingFields = wasLoading;
        addField.setEnabled(true); removeField.setEnabled(fields.size() > 1);
    }

    private int nextImageId() { return imageIds.values().stream().mapToInt(Integer::intValue).max().orElse(0) + 1; }

    private void chooseTrainingField() {
        final List<ImageChoice> open = openImages();
        final JComboBox<ImageChoice> choices = new JComboBox<>(open.toArray(ImageChoice[]::new));
        if (choices.getItemCount() == 0) return;
        if (JOptionPane.showConfirmDialog(this, choices, "Add an open image as a training field", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            final ImageChoice choice = (ImageChoice) choices.getSelectedItem();
            if (choice != null) addImageField(choice.image(), true);
        }
    }

    private void removeTrainingField() {
        if (fields.size() <= 1) return;
        final ImageChoice choice = (ImageChoice) fieldPicker.getSelectedItem();
        if (choice == null) return;
        fields.removeIf(item -> item.image() == choice.image());
        final boolean wasLoading = loadingFields; loadingFields = true;
        fieldPicker.removeItem(choice);
        if (fieldPicker.getItemCount() > 0) fieldPicker.setSelectedIndex(0);
        loadingFields = wasLoading;
        removeField.setEnabled(fields.size() > 1); selectField();
    }

    private void selectField() {
        final ImageChoice choice = (ImageChoice) fieldPicker.getSelectedItem();
        if (choice == null) return;
        changingImages = true;
        final ImagePlus image = choice.image();
        rebuildChannels(image);
        final AnalysisJob job = image == initialImage ? currentJobOrNull() : null;
        if (job != null) {
            dimension.setSelectedItem(job.selection().mode() == AnalysisSelection.Mode.STACK_3D ? DimensionMode.STACK : DimensionMode.PLANE);
            firstZ.setValue(job.selection().firstSlice()); lastZ.setValue(job.selection().lastSlice()); shownZ.setValue(job.selection().firstSlice()); frame.setValue(job.selection().frame());
            if (!job.selection().channels().isEmpty()) setChannel(markerChannel, job.selection().channels().get(0).sourceChannel());
            if (job.selection().channels().size() > 1) setChannel(nuclearChannel, job.selection().channels().get(1).sourceChannel());
        } else {
            firstZ.setValue(1); lastZ.setValue(image.getNSlices()); shownZ.setValue(Math.max(1, image.getZ())); frame.setValue(Math.max(1, image.getT()));
            dimension.setSelectedItem(image.getNSlices() > 1 ? DimensionMode.STACK : DimensionMode.PLANE);
        }
        final int max = image.getNSlices();
        setSpinnerRange(firstZ, 1, max); setSpinnerRange(lastZ, 1, max); setSpinnerRange(shownZ, 1, max); setSpinnerRange(frame, 1, image.getNFrames());
        changingImages = false;
        savedPreviewFresh = false; savedPreviewRoi = null;
        trainingCandidates.clear(); trainingEdits.clear(); runCandidates.clear(); runEdits.clear(); reviewerAddedRunIds.clear();
        runCandidatesToggle.setSelected(false); runCandidatesScroll.setVisible(false); updateRunCandidatesToggleText();
        trainingTableModel.setRowCount(0); runTableModel.setRowCount(0); selectedTrainingId = -1; selectedRunId = -1;
        updateCounts(true); updateCounts(false);
        updateZControls(); updateSourceSummary(); rebuildMeasurementChannels(); setCanvasSource(image); refreshPreview();
    }

    private void rebuildChannels(final ImagePlus image) {
        final DefaultComboBoxModel<ChannelChoice> marker = new DefaultComboBoxModel<>();
        final DefaultComboBoxModel<ChannelChoice> nuclear = new DefaultComboBoxModel<>();
        for (int channel = 1; channel <= image.getNChannels(); channel++) {
            final String label = channelLabel(image, channel);
            marker.addElement(new ChannelChoice(channel, label)); nuclear.addElement(new ChannelChoice(channel, label));
        }
        markerChannel.setModel(marker); nuclearChannel.setModel(nuclear);
        if (markerChannel.getItemCount() > 0) markerChannel.setSelectedIndex(0);
        if (nuclearChannel.getItemCount() > 1) nuclearChannel.setSelectedIndex(1);
        final AnalysisJob job = image == initialImage ? currentJobOrNull() : null;
        if (job != null && !job.selection().channels().isEmpty()) {
            setChannel(markerChannel, job.selection().channels().get(0).sourceChannel());
            setChannel(nuclearChannel, job.selection().channels().size() > 1 ? job.selection().channels().get(1).sourceChannel() : job.selection().channels().get(0).sourceChannel());
        }
    }

    private void updateZControls() {
        final ImagePlus image = selectedImage(); if (image == null) return;
        final boolean wasChanging = changingImages; changingImages = true;
        final int max = Math.max(1, image.getNSlices());
        if (!isThreeD()) lastZ.setValue(firstZ.getValue());
        final int first = number(firstZ), last = number(lastZ);
        shownZ.setValue(Math.max(first, Math.min(last, number(shownZ))));
        setSpinnerRange(firstZ, 1, max); setSpinnerRange(lastZ, first, max); setSpinnerRange(shownZ, first, Math.max(first, last));
        lastZ.setEnabled(isThreeD() && operationWorker == null);
        changingImages = wasChanging;
    }

    private void updateSourceSummary() {
        final ImagePlus image = selectedImage(); if (image == null) { sourceSummary.setText("No field selected"); return; }
        final String channel = channelName(markerChannel.getSelectedItem());
        final String dimensionLabel = isThreeD() ? "Z " + number(firstZ) + "–" + number(lastZ) + " · true 3D" : "Z " + number(firstZ) + " · 2D plane";
        final AnalysisJob job = image == initialImage ? currentJobOrNull() : null;
        final String scope = job == null ? "standalone field" : job.sectionId() + " · " + job.regions().size() + " captured ROI(s)";
        sourceSummary.setText(safeTitle(image) + " · " + image.getWidth() + "×" + image.getHeight() + "×" + image.getNSlices()
                + " · " + channel + " · " + dimensionLabel + " · " + scope);
        sourceSummary.setToolTipText("Pixel spacing: " + calibrationSummary(image.getCalibration()) + ". Source pixels and display settings are read-only to this workflow.");
    }

    private void inputChanged() {
        if (changingImages) return;
        savedPreviewFresh = false; savedPreviewRoi = null;
        updateSourceSummary(); rebuildMeasurementChannels(); refreshPreview();
        if (runCandidates.isEmpty()) return;
        runCounts.setText("Input settings changed · preview the detector again before analysing.");
    }

    private void rebuildMeasurementChannels() {
        final Set<Integer> previouslySelected = currentMeasurementChannels.stream()
                .filter(JCheckBox::isSelected)
                .map(check -> Integer.parseInt(check.getName().substring("cellsMeasureChannel".length())))
                .collect(java.util.stream.Collectors.toSet());
        measurementChannelsPanel.removeAll(); currentMeasurementChannels = new ArrayList<>();
        final ImagePlus image = selectedImage();
        if (image != null) {
            final int marker = selectedChannel(markerChannel, 1), nuclear = selectedChannel(nuclearChannel, marker);
            for (int c = 1; c <= image.getNChannels(); c++) {
                if (c == marker || c == nuclear) {
                    final JLabel required = new JLabel("C" + c + " · " + channelLabel(image, c) + " (detector input)");
                    required.setToolTipText("Required marker or nuclear input"); measurementChannelsPanel.add(required); continue;
                }
                final JCheckBox check = new JCheckBox("C" + c + " · " + channelLabel(image, c), previouslySelected.contains(c));
                check.setName("cellsMeasureChannel" + c);
                check.setToolTipText("Include this additional channel in the saved analysis");
                currentMeasurementChannels.add(check); measurementChannelsPanel.add(check);
            }
        }
        measurementChannelsPanel.revalidate(); measurementChannelsPanel.repaint();
    }

    private void refreshProfiles() {
        refreshProfiles(null);
    }

    private void refreshProfiles(final String statusAfterRefresh) {
        if (closed || operationWorker != null) return;
        startWork("Loading local detectors", cancelled -> {
            final List<Profile> found = new ArrayList<>(workflow.profiles());
            final Profile starter = workflow.starter();
            if (starter != null && found.stream().noneMatch(p -> p.id().equals(starter.id()))) found.add(0, starter);
            return found;
        }, found -> {
            profiles.clear(); profiles.addAll(found);
            final boolean wasLoading = loadingProfiles; loadingProfiles = true;
            final Profile selected = currentProfile;
            profilePicker.removeAllItems();
            for (final Profile profile : profiles) profilePicker.addItem(profile);
            if (selected != null && profiles.stream().anyMatch(profile -> sameProfileIdentity(profile, selected))) {
                selectComboProfile(selected);
            } else if (profiles.stream().anyMatch(Profile::starter)) {
                selectComboProfile(profiles.stream().filter(Profile::starter).findFirst().orElseThrow());
            } else if (!profiles.isEmpty()) {
                profilePicker.setSelectedIndex(0);
            }
            loadingProfiles = wasLoading;
            currentProfile = (Profile) profilePicker.getSelectedItem();
            if (currentProfile != null) selectProfile();
            status.setText(statusAfterRefresh != null ? statusAfterRefresh
                    : profiles.isEmpty() ? "No saved detectors yet. Train and save a local detector first."
                    : "Local detector library ready · " + profiles.size() + " detector(s).");
        });
    }

    private static boolean sameProfileIdentity(final Profile left, final Profile right) {
        return left.id().equals(right.id()) && left.version() == right.version()
                && left.fingerprint().equals(right.fingerprint());
    }

    private void selectComboProfile(final Profile profile) {
        for (int i = 0; i < profilePicker.getItemCount(); i++) {
            if (sameProfileIdentity(profilePicker.getItemAt(i), profile)) { profilePicker.setSelectedIndex(i); return; }
        }
    }

    private void selectProfile() {
        currentProfile = (Profile) profilePicker.getSelectedItem();
        if (currentProfile == null) { rebuildMeasurementChannels(); return; }
        savedPreviewFresh = false; savedPreviewRoi = null;
        setChannel(markerChannel, currentProfile.markerChannel()); setChannel(nuclearChannel, currentProfile.nuclearChannel());
        dimension.setSelectedItem(currentProfile.threeD() ? DimensionMode.STACK : DimensionMode.PLANE);
        minDiameter.setValue(currentProfile.minDiameter()); maxDiameter.setValue(currentProfile.maxDiameter());
        markerName.setText(currentProfile.marker());
        if (pages.getSelectedIndex() == 1) {
            runCandidates.clear(); runEdits.clear(); reviewerAddedRunIds.clear(); runTableModel.setRowCount(0);
            runCandidatesToggle.setSelected(false); runCandidatesScroll.setVisible(false); updateRunCandidatesToggleText();
            runCounts.setText("Saved detector selected · preview to see its count and review queue.");
        }
        updateSourceSummary(); rebuildMeasurementChannels(); refreshPreview();
    }

    private void importDetector() {
        final Path path = choose(false, false, "Import detector profile"); if (path == null) return;
        startWork("Importing local detector", cancelled -> workflow.importDetector(path), profile -> {
            currentProfile = profile; refreshProfiles("Imported " + profileLabel(profile));
        });
    }

    private void exportDetector() {
        final Profile profile = selectedProfile(); if (profile == null) { status.setText("Choose a saved detector to export."); return; }
        final Path path = choose(false, true, "Export detector profile"); if (path == null) return;
        startWork("Exporting detector", cancelled -> { workflow.exportDetector(profile, path); return path; }, saved -> status.setText("Detector exported: " + saved));
    }

    private void findTrainingCandidates() {
        final CapturedInput input;
        try { input = captureInput(true); } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        startWork("Finding candidates", cancelled -> {
            List<CellsEngine.Candidate> found = workflow.predict(input.image(), input.settings(), null, cancelled::get);
            found = CellsWorkflow.inScope(input.image(), input.job(), input.roi(), input.settings(), found, cancelled::get);
            return found;
        }, found -> {
            trainingCandidates.clear(); trainingCandidates.addAll(found); trainingEdits.clear(); selectedTrainingId = -1;
            rebuildCandidateTable(true); updateCounts(true); setCanvasScenes();
            status.setText("Training field ready · " + found.size() + " candidates. Label cells, rejects and uncertain objects explicitly.");
        });
    }

    private void previewTrainingDetector() {
        final CapturedInput input;
        try { input = captureInput(true); } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        if (examples.isEmpty()) { status.setText("Label cells and rejects in one or more training fields before previewing a fitted detector."); return; }
        final List<Example> exampleSnapshot = List.copyOf(examples);
        startWork("Fitting detector preview", cancelled -> {
            final CellsEngine.Model model = workflow.fit(exampleSnapshot);
            List<CellsEngine.Candidate> found = workflow.predict(input.image(), input.settings(), null, cancelled::get);
            found = CellsEngine.classify(found, model);
            found = CellsWorkflow.inScope(input.image(), input.job(), input.roi(), input.settings(), found, cancelled::get);
            return new TrainingPreview(model, found);
        }, result -> {
            draftModel = result.model(); trainingCandidates.clear(); trainingCandidates.addAll(result.candidates());
            trainingEdits.clear(); selectedTrainingId = -1; rebuildCandidateTable(true); updateCounts(true); setCanvasScenes();
            status.setText("Preview ready · scores rank suggestions only. Review the labels before saving.");
        });
    }

    private record TrainingPreview(CellsEngine.Model model, List<CellsEngine.Candidate> candidates) { }

    private void decide(final boolean training, final Decision decision) {
        final CellsEngine.Candidate candidate = selectedCandidate(training);
        if (candidate == null) { status.setText("Select a candidate first."); return; }
        if (!training) {
            final EditState edit = runEdits.computeIfAbsent(candidate.id(), ignored -> new EditState());
            edit.decision = decision; updateCandidateRow(false, candidate.id()); updateCounts(false); setCanvasScenes();
            status.setText("Review decision saved for this image."); return;
        }
        final CapturedInput input;
        try { input = captureInput(true); } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        startWork("Saving training label", cancelled -> workflow.example(input.image(), input.settings(), candidate, decision), example -> {
            final EditState edit = trainingEdits.computeIfAbsent(candidate.id(), ignored -> new EditState());
            edit.decision = decision; replaceExample(example); updateCandidateRow(true, candidate.id()); updateCounts(true); setCanvasScenes();
            status.setText("Training label saved as " + decision.name().toLowerCase() + ".");
        });
    }

    private void replaceExample(final Example example) {
        putExample(examples, example);
        updateCounts(true);
    }

    private static void putExample(final List<Example> draft, final Example example) {
        draft.removeIf(existing -> existing.source().equals(example.source())
                && Double.doubleToLongBits(existing.x()) == Double.doubleToLongBits(example.x())
                && Double.doubleToLongBits(existing.y()) == Double.doubleToLongBits(example.y())
                && existing.z() == example.z());
        draft.add(example);
    }

    private void addMissing(final boolean training, final double x, final double y, final int z) {
        final ImagePlus image = activeImage(training);
        final CapturedInput input;
        try { input = captureInput(training); } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        final int id = nextCandidateId(training);
        final CellsEngine.Mark mark = new CellsEngine.Mark(id, x, y, z);
        startWork("Growing a seeded body mask", cancelled -> {
            final CellsEngine.Candidate candidate = CellsEngine.seededBody(image, input.settings(), mark, cancelled::get);
            final List<CellsEngine.Candidate> checked = CellsWorkflow.inScope(image, input.job(), input.roi(), input.settings(), List.of(candidate), cancelled::get);
            if (checked.isEmpty()) throw new IllegalArgumentException("The new centre is outside the current analysis region.");
            final CellsEngine.Candidate accepted = checked.get(0);
            final Example example = training ? workflow.example(image, input.settings(), accepted, Decision.CELL) : null;
            return new AddedCandidate(accepted, example);
        }, added -> {
            final CellsEngine.Candidate candidate = added.candidate();
            candidates(training).add(candidate);
            final EditState edit = edits(training).computeIfAbsent(candidate.id(), ignored -> new EditState());
            edit.decision = Decision.CELL;
            if (training && added.example() != null) replaceExample(added.example());
            if (training) selectedTrainingId = candidate.id();
            else { selectedRunId = candidate.id(); reviewerAddedRunIds.add(candidate.id()); }
            rebuildCandidateTable(training); updateCounts(training); setCanvasScenes();
            status.setText("Added cell ID " + candidate.id() + " on Z " + candidate.z() + ". Its body mask can be painted, erased or skipped.");
        });
    }

    private void paintBody(final boolean training, final int id, final double x, final double y,
            final int z, final boolean erase) {
        final CellsEngine.Candidate candidate = findCandidate(training, id);
        final ImagePlus image = activeImage(training);
        if (candidate == null || image == null) return;
        final int first = number(firstZ), height = image.getHeight(), width = image.getWidth();
        if (z < first || z > number(lastZ)) { status.setText("The selected Z plane is outside the current stack range."); return; }
        final long planeArea = (long) width * height;
        if (planeArea <= 0 || planeArea * image.getNSlices() > Integer.MAX_VALUE) { status.setText("This stack is too large for safe body-mask editing."); return; }
        final EditState state = edits(training).computeIfAbsent(id, ignored -> new EditState());
        if (state.body == null) {
            state.body = new BitSet();
            for (final int voxel : candidate.voxels()) if (voxel >= 0) state.body.set(voxel);
        }
        final int radius = 3;
        final int centerX = (int) Math.round(x), centerY = (int) Math.round(y), zOffset = z - first;
        for (int dy = -radius; dy <= radius; dy++) for (int dx = -radius; dx <= radius; dx++) {
            if (dx * dx + dy * dy > radius * radius) continue;
            final int px = centerX + dx, py = centerY + dy;
            if (px < 0 || py < 0 || px >= width || py >= height) continue;
            final int index = Math.toIntExact(((long) zOffset * height + py) * width + px);
            if (erase) state.body.clear(index); else state.body.set(index);
        }
        state.bodyChanged = true; updateCandidateRow(training, id); setCanvasScenes();
    }

    private void clearSelectedBody(final boolean training) {
        final int id = selectedId(training); if (id < 0) return;
        final EditState state = edits(training).computeIfAbsent(id, ignored -> new EditState());
        state.body = new BitSet(); state.bodyChanged = true; updateCandidateRow(training, id); setCanvasScenes();
    }

    private void updateSkipBody() {
        if (updatingSkipBody) return;
        final boolean training = pages.getSelectedIndex() == 0;
        final int id = selectedId(training);
        if (id < 0) return;
        final EditState state = edits(training).computeIfAbsent(id, ignored -> new EditState());
        state.skipBody = skipBody.isSelected(); updateCandidateRow(training, id); updateCounts(training); setCanvasScenes();
    }

    private void selectCandidate(final boolean training, final int id) {
        if (training) selectedTrainingId = id; else selectedRunId = id;
        updatingSkipBody = true;
        final EditState state = edits(training).get(id);
        skipBody.setSelected(state != null && state.skipBody);
        skipBody.setEnabled(id > 0);
        updatingSkipBody = false;
        final CellsEngine.Candidate candidate = findCandidate(training, id);
        final Decision decision = state == null ? Decision.AUTO : state.decision;
        if (candidate != null && candidate.bodyNeedsReview() && decision != Decision.REJECT
                && !(state != null && state.skipBody)) {
            status.setText("This candidate's body outline needs review before measurements. Paint or erase it, or skip its body mask.");
        }
        setCanvasScenes();
    }

    private void tableSelection(final ListSelectionEvent event, final boolean training) {
        if (event.getValueIsAdjusting()) return;
        final JTable table = training ? trainingTable : runTable;
        final int row = table.getSelectedRow();
        if (row < 0) return;
        final int id = ((Number) table.getValueAt(row, 0)).intValue(); selectCandidate(training, id);
    }

    private void trainAndRunTableSelection(final JTable table, final boolean training) {
        table.getSelectionModel().addListSelectionListener(event -> tableSelection(event, training));
    }

    private void previewSavedDetector() {
        final Profile profile = selectedProfile(); if (profile == null) { status.setText("Choose a local detector first."); return; }
        final CapturedInput input;
        try { input = captureInput(false); validateProfile(profile, input.image(), input.settings()); }
        catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        startWork("Previewing saved detector", cancelled -> {
            List<CellsEngine.Candidate> found = workflow.predict(input.image(), input.settings(), profile, cancelled::get);
            found = CellsWorkflow.inScope(input.image(), input.job(), input.roi(), input.settings(), found, cancelled::get);
            return found;
        }, found -> {
            runCandidates.clear(); runCandidates.addAll(found); runEdits.clear(); reviewerAddedRunIds.clear(); selectedRunId = -1;
            savedPreviewFresh = true; savedPreviewImage = input.image(); savedPreviewSettings = input.settings();
            savedPreviewProfile = profile; savedPreviewJob = input.job(); savedPreviewRoi = snapshotRoi(input.roi());
            rebuildCandidateTable(false); updateCounts(false); setCanvasScenes();
            status.setText("Preview ready · inspect the rings and held-for-review count before analysis.");
        });
    }

    private Supplier<Path> projectResultsFolder = () -> null;

    void setProjectResultsFolder(final Supplier<Path> folder) {
        projectResultsFolder = Objects.requireNonNull(folder);
    }

    private void analyseCurrent() {
        final Profile profile = selectedProfile(); if (profile == null) { status.setText("Choose a saved detector first."); return; }
        if (!savedPreviewFresh) { status.setText("Preview the saved detector before analysing this image."); return; }
        final CapturedInput input;
        try { input = captureInput(false); validateProfile(profile, input.image(), input.settings()); }
        catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        if (!savedPreviewFresh || savedPreviewImage != input.image() || !Objects.equals(savedPreviewSettings, input.settings())
                || savedPreviewProfile == null || !savedPreviewProfile.fingerprint().equals(profile.fingerprint())
                || !sameScope(savedPreviewJob, input.job()) || !sameRoi(savedPreviewRoi, input.roi())) {
            savedPreviewFresh = false; savedPreviewRoi = null;
            status.setText("The image, detector, settings or ROI changed. Preview the detector again before analysing."); return;
        }
        final Path projectFolder = input.job() == null ? null : projectResultsFolder.get();
        final Path folder = projectFolder == null ? choose(true, false, "Choose results folder") : projectFolder;
        if (folder == null) return;
        final List<Edit> entries = captureEdits(false);
        final int[] channels = selectedMeasurementChannels(input.image());
        startWork("Analysing selected image", cancelled -> {
            if (projectFolder != null) java.nio.file.Files.createDirectories(projectFolder);
            return workflow.analyse(folder, input.image(), input.job(), input.roi(), input.settings(), profile, entries, channels, cancelled::get);
        },
                output -> {
                    lastAnalysisOutput = output;
                    openResultsFolder.setEnabled(true);
                    status.setText("Analysis complete: " + output);
                });
    }

    private void improveDetector() {
        final Profile profile = selectedProfile(); if (profile == null) { status.setText("Choose a saved detector first."); return; }
        final ImagePlus image = selectedImage(); if (image == null) return;
        final boolean useReview = savedPreviewFresh && savedPreviewImage == image && savedPreviewProfile != null
                && savedPreviewProfile.fingerprint().equals(profile.fingerprint());
        final CellsEngine.Settings reviewedSettings = savedPreviewSettings;
        final List<Edit> explicitLabels = useReview ? captureEdits(false).stream()
                .filter(edit -> edit.decision() != Decision.AUTO).toList() : List.of();
        setBusyMessage("Loading saved training examples");
        startWork("Loading examples for detector improvement", cancelled -> {
            final List<Example> draft = new ArrayList<>(workflow.examples(profile));
            for (final Edit label : explicitLabels) {
                if (cancelled.get()) throw new CancellationException();
                putExample(draft, workflow.example(image, reviewedSettings, label.cell(), label.decision()));
            }
            return draft;
        }, loaded -> {
            examples.clear(); examples.addAll(loaded); trainingBaseProfile = profile;
            detectorName.setText(profile.name()); markerName.setText(profile.marker());
            setChannel(markerChannel, profile.markerChannel()); setChannel(nuclearChannel, profile.nuclearChannel());
            dimension.setSelectedItem(profile.threeD() ? DimensionMode.STACK : DimensionMode.PLANE);
            minDiameter.setValue(profile.minDiameter()); maxDiameter.setValue(profile.maxDiameter());
            pages.setSelectedIndex(0); updateCounts(true);
            final String carried = explicitLabels.isEmpty() ? "" : " · " + explicitLabels.size() + " reviewed labels included";
            status.setText("Improve " + profileLabel(profile) + carried + " · Save detector creates a new version.");
        });
    }

    private void openResultsFolder() {
        final Path folder = lastAnalysisOutput;
        if (folder == null || !java.nio.file.Files.isDirectory(folder)) {
            status.setText("Run an analysis first to create a results folder.");
            return;
        }
        if (!java.awt.Desktop.isDesktopSupported()
                || !java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
            status.setText("Results folder: " + folder);
            return;
        }
        try {
            java.awt.Desktop.getDesktop().open(folder.toFile());
            status.setText("Opened results folder: " + folder);
        } catch (java.io.IOException | UnsupportedOperationException error) {
            status.setText("Could not open results folder: " + rootMessage(error));
        }
    }

    private void saveDetector() {
        if (examples.isEmpty()) { status.setText("Save at least one labeled cell or reject before saving a detector."); return; }
        final ImagePlus image = activeImage(true); final CapturedInput input;
        try { input = captureInput(true); } catch (RuntimeException error) { status.setText(error.getMessage()); return; }
        final String name = detectorName.getText().trim(), marker = markerName.getText().trim();
        if (name.isBlank()) { status.setText("Enter a detector name."); return; }
        if (marker.isBlank()) { status.setText("Enter the marker name."); return; }
        final List<Example> exampleSnapshot = List.copyOf(examples); final Profile previous = trainingBaseProfile;
        startWork("Saving new detector version", false, cancelled -> workflow.save(name, marker, image, input.settings(), exampleSnapshot, previous), saved -> {
            currentProfile = saved; trainingBaseProfile = saved;
            refreshProfiles("Saved " + profileLabel(saved) + ". Older versions remain available.");
        });
    }

    private void saveExamples() {
        if (examples.isEmpty()) { status.setText("Label at least one training example first."); return; }
        final Path path = choose(false, true, "Save training examples"); if (path == null) return;
        final List<Example> snapshot = List.copyOf(examples);
        startWork("Saving training examples", cancelled -> { workflow.saveDraft(path, snapshot); return path; }, saved -> status.setText("Training examples saved: " + saved));
    }

    private void resumeExamples() {
        final Path path = choose(false, false, "Resume training examples"); if (path == null) return;
        startWork("Resuming training examples", cancelled -> workflow.loadDraft(path), loaded -> {
            examples.clear(); examples.addAll(loaded);
            updateCounts(true); status.setText("Resumed " + examples.size() + " saved training example(s). You can fit a preview, label more examples or save a new detector version.");
        });
    }

    private void runBatch() {
        final Profile profile = selectedProfile(); if (profile == null) { status.setText("Choose a saved detector first."); return; }
        if (batchTable.isEditing() && !batchTable.getCellEditor().stopCellEditing()) return;
        final List<BatchItem> items = captureBatchItems(profile);
        if (items.isEmpty()) { status.setText("Select at least one open image in the batch list."); return; }
        final Path parent = choose(true, false, "Choose batch output folder"); if (parent == null) return;
        final List<BatchItem> itemSnapshot = List.copyOf(items);
        final int[] measurementChannels = selectedMeasurementChannels(selectedImage());
        startBatchWork(parent, profile, itemSnapshot, measurementChannels);
    }

    private void startBatchWork(final Path parent, final Profile profile, final List<BatchItem> items,
            final int[] channels) {
        if (closed || operationWorker != null) return;
        operationCancellable = true;
        final long token = ++generation; final AtomicBoolean stop = new AtomicBoolean(); cancellation = stop;
        setBusy(true, "Running selected images");
        operationWorker = new SwingWorker<List<BatchOutcome>, BatchOutcome>() {
            @Override protected List<BatchOutcome> doInBackground() {
                final List<BatchOutcome> outcomes = new ArrayList<>();
                for (int i = 0; i < items.size(); i++) {
                    if (stop.get() || isCancelled()) break;
                    final BatchItem item = items.get(i); final int row = item.row();
                    try {
                        if (!item.issue().isBlank()) throw new IllegalArgumentException(item.issue());
                        validateProfile(profile, item.image(), item.settings(), item.threeD());
                        final int[] imageChannels = channelsFor(item.image(), channels);
                        final CellsBatchStore.RunKey runKey = CellsBatchStore.key(
                                item.image(), item.job(), item.roi(), item.settings(),
                                profile, imageChannels, stop::get);
                        try (CellsBatchStore.Lease ignored = CellsBatchStore.acquire(
                                parent, runKey, stop::get)) {
                            final var previous = CellsBatchStore.findCompleted(
                                    parent, runKey, stop::get);
                            if (previous.isPresent()) {
                                final BatchOutcome outcome = new BatchOutcome(row,
                                        "Complete", "Resumed saved output: "
                                                + previous.get());
                                outcomes.add(outcome); publish(outcome);
                                continue;
                            }
                            List<CellsEngine.Candidate> candidates = workflow.predict(
                                    item.image(), item.settings(), profile, stop::get);
                            candidates = CellsWorkflow.inScope(item.image(), item.job(),
                                    item.roi(), item.settings(), candidates, stop::get);
                            final List<Edit> entries = candidates.stream()
                                    .map(candidate -> new Edit(candidate, Decision.AUTO,
                                            false, null)).toList();
                            final Path output = workflow.analyse(parent, item.image(),
                                    item.job(), item.roi(), item.settings(), profile,
                                    entries, imageChannels, stop::get);
                            // Once the atomic result folder exists, finish recording it even if
                            // the user pressed Cancel during the final publication step.
                            CellsBatchStore.recordCompleted(parent, runKey, output,
                                    () -> false);
                            final BatchOutcome outcome = new BatchOutcome(row,
                                    "Complete", output.toString());
                            outcomes.add(outcome); publish(outcome);
                        }
                    } catch (CancellationException error) {
                        final BatchOutcome outcome = new BatchOutcome(row, "Cancelled", "Stopped by user"); outcomes.add(outcome); publish(outcome); break;
                    } catch (Exception error) {
                        final BatchOutcome outcome = new BatchOutcome(row, "Failed", rootMessage(error)); outcomes.add(outcome); publish(outcome);
                    }
                }
                return outcomes;
            }
            @Override protected void process(final List<BatchOutcome> chunks) { for (final BatchOutcome outcome : chunks) updateBatchRow(outcome); }
            @Override protected void done() {
                if (operationWorker != this) return;
                operationWorker = null;
                if (closed || token != generation) return;
                setBusy(false, "");
                try { get(); status.setText(stop.get() ? "Batch stopped. Finished rows and errors are recorded." : "Batch finished. Check each image's status and output folder."); }
                catch (Exception error) { status.setText(rootMessage(error)); }
            }
        };
        operationWorker.execute();
    }

    private void updateBatchRow(final BatchOutcome outcome) {
        if (outcome.modelRow() < 0 || outcome.modelRow() >= batchTableModel.getRowCount()) return;
        final Object value = batchTableModel.getValueAt(outcome.modelRow(), 1);
        if (value instanceof ImageCell cell) batchStatuses.put(cell.image(), new BatchStatus(
                Boolean.TRUE.equals(batchTableModel.getValueAt(outcome.modelRow(), 0)), outcome.status(), outcome.detail()));
        batchTableModel.setValueAt(outcome.status(), outcome.modelRow(), 3); batchTableModel.setValueAt(outcome.detail(), outcome.modelRow(), 4);
    }

    private void refreshOpenFields() {
        if (closed) return;
        final List<ImageChoice> open = openImages();
        batchTableModel.setRowCount(0);
        for (final ImageChoice choice : open) {
            final BatchStatus old = batchStatuses.get(choice.image());
            final boolean selected = old == null ? choice.image() == initialImage : old.selected();
            final String dimensionText = choice.image().getWidth() + "×" + choice.image().getHeight() + "×" + choice.image().getNSlices();
            batchTableModel.addRow(new Object[]{selected, new ImageCell(choice.image(), choice.label()), dimensionText,
                    old == null ? "Ready" : old.status(), old == null ? "" : old.detail()});
        }
    }

    private static final class ImageCell {
        private final ImagePlus image;
        private final String label;
        ImageCell(final ImagePlus image, final String label) { this.image = image; this.label = label; }
        ImagePlus image() { return image; }
        @Override public String toString() { return label; }
    }

    private List<ImageChoice> openImages() {
        final List<ImageChoice> result = new ArrayList<>();
        final int[] ids = WindowManager.getIDList();
        if (ids != null) for (final int id : ids) {
            final ImagePlus image = WindowManager.getImage(id);
            if (image != null && result.stream().noneMatch(choice -> choice.image() == image)) {
                final String label = safeTitle(image) + " · " + image.getWidth() + "×" + image.getHeight() + "×" + image.getNSlices();
                result.add(new ImageChoice(image, id, label)); imageIds.putIfAbsent(image, id);
            }
        }
        if (initialImage != null && result.stream().noneMatch(choice -> choice.image() == initialImage)) {
            result.add(0, new ImageChoice(initialImage, imageIds.computeIfAbsent(initialImage, ignored -> nextImageId()), safeTitle(initialImage)));
        }
        return result;
    }

    private List<BatchItem> captureBatchItems(final Profile profile) {
        final List<BatchItem> selected = new ArrayList<>();
        for (int row = 0; row < batchTableModel.getRowCount(); row++) if (Boolean.TRUE.equals(batchTableModel.getValueAt(row, 0))) {
            final ImageCell cell = (ImageCell) batchTableModel.getValueAt(row, 1);
            final ImagePlus image = cell.image();
            AnalysisJob job = null; Roi roi = null; CellsEngine.Settings settings = null; String issue = "";
            try {
                job = image == initialImage ? capture.get() : null;
                if (job != null && !current.test(job)) throw new IllegalArgumentException("The captured section changed; refresh its input first.");
                roi = job == null ? cloneRoi(image) : null;
                settings = settingsFor(image, job); validateProfile(profile, image, settings, isThreeD());
            } catch (RuntimeException error) { issue = rootMessage(error); }
            selected.add(new BatchItem(image, imageIds.getOrDefault(image, -1), row, job, roi, settings, isThreeD(), issue));
        }
        return selected;
    }

    private void setCanvasTool(final CellsCanvas.Tool tool) {
        trainingCanvas.setTool(tool); runCanvas.setTool(tool);
        if (tool == CellsCanvas.Tool.SELECT) return;
        if (tool == CellsCanvas.Tool.ADD && pages.getSelectedIndex() == 0) status.setText("Click the missing cell centre in the image; it receives one ID across the selected Z range.");
        else if (tool == CellsCanvas.Tool.PAINT || tool == CellsCanvas.Tool.ERASE) status.setText("Drag on the current Z plane to edit the body. The count is separate; skip a poor body mask to keep it.");
    }

    private void rebuildCandidateTable(final boolean training) {
        final DefaultTableModel model = training ? trainingTableModel : runTableModel;
        model.setRowCount(0);
        final Map<Integer, EditState> editStates = edits(training);
        for (final CellsEngine.Candidate candidate : candidates(training)) {
            final EditState edit = editStates.get(candidate.id());
            final Decision decision = edit == null ? Decision.AUTO : edit.decision;
            model.addRow(new Object[]{candidate.id(), detectorLabel(training, candidate), reviewLabel(decision),
                    candidate.centreZ(), candidate.score() >= 0 ? candidate.score() : "—",
                    candidateNote(candidate, edit, decision)});
        }
        final JTable table = training ? trainingTable : runTable;
        table.getColumnModel().getColumn(0).setMaxWidth(55); table.getColumnModel().getColumn(1).setPreferredWidth(105);
        table.getColumnModel().getColumn(2).setPreferredWidth(85); table.getColumnModel().getColumn(3).setMaxWidth(55);
        table.getColumnModel().getColumn(4).setPreferredWidth(75); table.getColumnModel().getColumn(5).setPreferredWidth(145);
    }

    private void updateCandidateRow(final boolean training, final int id) {
        final JTable table = training ? trainingTable : runTable;
        for (int row = 0; row < table.getRowCount(); row++) if (((Number) table.getValueAt(row, 0)).intValue() == id) {
            final EditState edit = edits(training).get(id); final CellsEngine.Candidate candidate = findCandidate(training, id);
            table.setValueAt(candidate == null ? "—" : detectorLabel(training, candidate), row, 1);
            table.setValueAt(reviewLabel(edit == null ? Decision.AUTO : edit.decision), row, 2);
            table.setValueAt(candidate == null ? "" : candidateNote(candidate, edit, edit == null ? Decision.AUTO : edit.decision), row, 5);
            return;
        }
    }

    private static String candidateNote(final CellsEngine.Candidate candidate, final EditState edit,
            final Decision decision) {
        if (decision == Decision.REJECT || candidate.status() == CellsEngine.Status.REJECTED) return "";
        if (edit != null && edit.skipBody) return "Body skipped";
        if (candidate.bodyNeedsReview()) return candidate.clipped() ? "Outline + edge review" : "Needs outline review";
        return candidate.clipped() ? "Review edge" : "";
    }

    private String detectorLabel(final boolean training, final CellsEngine.Candidate candidate) {
        if (training) return "Candidate";
        if (reviewerAddedRunIds.contains(candidate.id())) return "Added by you";
        return switch (candidate.status()) {
            case COUNTED -> "Count";
            case REVIEW -> "Review";
            case REJECTED -> "Reject";
            case UNMARKED -> "Unmarked";
        };
    }

    private static String reviewLabel(final Decision decision) {
        return switch (decision) {
            case AUTO -> "Pending";
            case CELL -> "Accepted";
            case REJECT -> "Rejected";
            case UNSURE -> "Unsure";
        };
    }

    private void updateCounts(final boolean training) {
        if (training) {
            long positive = examples.stream().filter(e -> e.decision() == Decision.CELL).count();
            long negative = examples.stream().filter(e -> e.decision() == Decision.REJECT).count();
            long unsure = examples.stream().filter(e -> e.decision() == Decision.UNSURE).count();
            trainingCounts.setText("<html><b>" + positive + " cells</b> · " + negative + " rejects<br>"
                    + unsure + " unsure · " + examples.size() + " examples</html>");
            trainingCounts.setMaximumSize(new Dimension(Integer.MAX_VALUE, trainingCounts.getPreferredSize().height));
            if (trainingCounts.getParent() != null) trainingCounts.getParent().revalidate();
        } else {
            updateRunCandidatesToggleText();
            final List<CellsEngine.Candidate> automatic = runCandidates.stream()
                    .filter(candidate -> !reviewerAddedRunIds.contains(candidate.id())).toList();
            final long counted = automatic.stream().filter(c -> c.status() == CellsEngine.Status.COUNTED).count();
            final long held = automatic.stream().filter(c -> c.status() == CellsEngine.Status.REVIEW).count();
            final long rejectedByDetector = automatic.stream().filter(c -> c.status() == CellsEngine.Status.REJECTED).count();
            final long unmarked = automatic.stream().filter(c -> c.status() == CellsEngine.Status.UNMARKED).count();
            final long accepted = runEdits.entrySet().stream().filter(e -> !reviewerAddedRunIds.contains(e.getKey()) && e.getValue().decision == Decision.CELL).count();
            final long rejected = runEdits.entrySet().stream().filter(e -> !reviewerAddedRunIds.contains(e.getKey()) && e.getValue().decision == Decision.REJECT).count();
            final long unsure = runEdits.entrySet().stream().filter(e -> !reviewerAddedRunIds.contains(e.getKey()) && e.getValue().decision == Decision.UNSURE).count();
            final long skipped = runEdits.values().stream().filter(e -> e.skipBody).count();
            final long outlineReview = runCandidates.stream().filter(candidate -> {
                final EditState edit = runEdits.get(candidate.id());
                return candidate.bodyNeedsReview()
                        && candidate.status() != CellsEngine.Status.REJECTED
                        && (edit == null || edit.decision != Decision.REJECT)
                        && (edit == null || !edit.skipBody);
            }).count();
            runCounts.setText("<html><b>Saved detector:</b> " + counted + " count · " + held + " review<br>"
                    + rejectedByDetector + " reject · " + unmarked + " unmarked<br><b>Your changes:</b> "
                    + accepted + " accepted · " + rejected + " rejected · " + unsure + " unsure<br>"
                    + reviewerAddedRunIds.size() + " added · " + skipped + " body skipped<br><b>Outline review:</b> "
                    + outlineReview + " need a check<br>Rings: green count · amber review · red reject · violet added</html>");
            runCounts.setToolTipText("Candidates with this warning need the body outline checked before measurements.");
            runCounts.setMaximumSize(new Dimension(Integer.MAX_VALUE, runCounts.getPreferredSize().height));
            if (runCounts.getParent() != null) runCounts.getParent().revalidate();
        }
    }

    private void updateRunCandidatesToggleText() {
        final String action = runCandidatesToggle.isSelected() ? "Hide" : "Show";
        final String count = runCandidates.isEmpty() ? "" : " (" + runCandidates.size() + ")";
        runCandidatesToggle.setText(action + " candidates" + count);
    }

    private void setCanvasScenes() {
        final ImagePlus image = selectedImage();
        if (image == null) return;
        setCanvasSource(image);
        final BufferedImage preview = previewCache.get(new PreviewKey(image, previewChannel, number(shownZ), number(frame)));
        trainingCanvas.setScene(preview, number(shownZ), number(firstZ), trainingCandidates, materializeEdits(true), selectedTrainingId);
        runCanvas.setScene(preview, number(shownZ), number(firstZ), runCandidates, materializeEdits(false), selectedRunId,
                reviewerAddedRunIds);
        trainingCanvas.repaint(); runCanvas.repaint();
    }

    private void setCanvasSource(final ImagePlus image) { trainingCanvas.setSource(image); runCanvas.setSource(image); }

    private void refreshPreview() {
        if (closed) return;
        final ImagePlus image = selectedImage(); if (image == null) return;
        final int channel = selectedChannel(markerChannel, 1), z = number(shownZ), t = number(frame);
        previewChannel = channel;
        final PreviewKey key = new PreviewKey(image, channel, z, t);
        final BufferedImage cached = previewCache.get(key);
        if (cached != null) { setCanvasScenes(); return; }
        if (previewWorker != null) { if (previewCancellation != null) previewCancellation.set(true); previewWorker.cancel(true); }
        final AtomicBoolean stop = new AtomicBoolean(); previewCancellation = stop;
        previewWorker = new SwingWorker<>() {
            @Override protected BufferedImage doInBackground() { return renderPlane(image, channel, z, t, stop::get); }
            @Override protected void done() {
                if (previewWorker != this || closed) return;
                previewWorker = null;
                try { final BufferedImage rendered = get(); previewCache.put(key, rendered); setCanvasScenes(); }
                catch (Exception error) { if (!stop.get()) status.setText(rootMessage(error)); }
            }
        };
        previewWorker.execute();
    }

    private static BufferedImage renderPlane(final ImagePlus image, final int channel, final int z,
            final int frame, final BooleanSupplierCancelled cancelled) {
        if (image == null || channel < 1 || channel > image.getNChannels() || z < 1 || z > image.getNSlices() || frame < 1 || frame > image.getNFrames())
            throw new IllegalArgumentException("Preview channel, Z or frame is outside this image.");
        final int stackIndex = image.getStackIndex(channel, z, frame);
        final Object pixels = image.getStack().getPixels(stackIndex);
        final int sourceWidth = image.getWidth(), sourceHeight = image.getHeight();
        final double scale = Math.min(1, 1000.0 / Math.max(sourceWidth, sourceHeight));
        final int width = Math.max(1, (int) Math.ceil(sourceWidth * scale));
        final int height = Math.max(1, (int) Math.ceil(sourceHeight * scale));
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < sourceWidth * sourceHeight; i++) {
            if ((i & 0x3fff) == 0 && cancelled.get()) throw new CancellationException();
            final double value = pixel(pixels, i);
            if (Double.isFinite(value)) { min = Math.min(min, value); max = Math.max(max, value); }
        }
        final BufferedImage preview = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        final double range = max - min;
        for (int y = 0; y < height; y++) {
            if (cancelled.get()) throw new CancellationException();
            final int sourceY = Math.min(sourceHeight - 1, (int) (y / scale));
            for (int x = 0; x < width; x++) {
                final int sourceX = Math.min(sourceWidth - 1, (int) (x / scale));
                final double value = pixel(pixels, sourceY * sourceWidth + sourceX);
                final int gray = !Double.isFinite(value) || !Double.isFinite(range) || range <= 0 ? 0
                        : (int) Math.round(255 * Math.max(0, Math.min(1, (value - min) / range)));
                preview.setRGB(x, y, (gray << 16) | (gray << 8) | gray);
            }
        }
        return preview;
    }

    private static double pixel(final Object pixels, final int index) {
        if (pixels instanceof byte[] values) return values[index] & 0xff;
        if (pixels instanceof short[] values) return values[index] & 0xffff;
        if (pixels instanceof float[] values) return values[index];
        if (pixels instanceof int[] values) return values[index];
        throw new IllegalArgumentException("Unsupported pixel type for cell preview.");
    }

    private void updateSceneForSelectedPage() {
        final String page = pages.getSelectedIndex() == 0 ? "Train a detector" : "Use saved detector";
        if (!page.equals(previousTab)) { previousTab = page; selectTool.setSelected(true); setCanvasTool(CellsCanvas.Tool.SELECT); }
        setCanvasScenes(); updateSourceSummary();
    }

    private void setBusyMessage(final String message) { status.setText(message); }

    private <T> void startWork(final String label, final Work<T> work, final Consumer<T> done) {
        startWork(label, true, work, done);
    }

    private <T> void startWork(final String label, final boolean cancellable,
            final Work<T> work, final Consumer<T> done) {
        if (closed || operationWorker != null) return;
        operationCancellable = cancellable;
        final long token = ++generation; final AtomicBoolean stop = new AtomicBoolean(); cancellation = stop;
        setBusy(true, label);
        final SwingWorker<T, Void> next = new SwingWorker<>() {
            @Override protected T doInBackground() throws Exception { return work.run(() -> stop.get() || isCancelled()); }
            @Override protected void done() {
                if (operationWorker != this) return;
                operationWorker = null;
                if (closed || token != generation) return;
                setBusy(false, "");
                operationCancellable = true;
                try { done.accept(get()); }
                catch (Exception error) {
                    final Throwable cause = error.getCause() == null ? error : error.getCause();
                    status.setText(stop.get() || cause instanceof CancellationException ? "Operation cancelled." : rootMessage(cause));
                }
            }
        };
        operationWorker = next; next.execute();
    }

    private void setBusy(final boolean busy, final String label) {
        progress.setIndeterminate(busy); progress.setString(busy ? label + "…" : "Ready");
        cancel.setEnabled(busy && operationCancellable);
        cancel.setToolTipText(busy && !operationCancellable ? "Saving the new detector version; this short publish cannot be cancelled." : null);
        setComponentsBusy(this, busy);
        if (!busy) {
            updateZControls(); removeField.setEnabled(fields.size() > 1);
            skipBody.setEnabled(selectedId(pages.getSelectedIndex() == 0) > 0);
        }
        if (busy) status.setText(label + "…");
    }

    private void setComponentsBusy(final java.awt.Component component, final boolean busy) {
        if (component instanceof javax.swing.AbstractButton button && button != cancel) {
            button.setEnabled(button == openResultsFolder ? !busy && lastAnalysisOutput != null : !busy);
        }
        if (component instanceof javax.swing.JComboBox<?> combo) combo.setEnabled(!busy);
        if (component instanceof JSpinner spinner) spinner.setEnabled(!busy);
        if (component instanceof JTable table) table.setEnabled(!busy);
        if (component instanceof java.awt.Container container) for (final java.awt.Component child : container.getComponents()) setComponentsBusy(child, busy);
    }

    private void cancelWork() {
        if (operationCancellable && cancellation != null && operationWorker != null) { cancellation.set(true); operationWorker.cancel(true); status.setText("Cancelling after the current safe step…"); }
        if (previewCancellation != null && previewWorker != null) { previewCancellation.set(true); previewWorker.cancel(true); }
    }

    private CapturedInput captureInput(final boolean training) {
        final ImagePlus image = activeImage(training);
        if (image == null) throw new IllegalArgumentException("Choose an open image first.");
        final AnalysisJob job;
        try { job = image == initialImage ? capture.get() : null; }
        catch (RuntimeException error) { throw new IllegalArgumentException("The captured analysis input is not ready: " + rootMessage(error), error); }
        if (job != null && !current.test(job)) throw new IllegalArgumentException("The captured section changed. Refresh the AtlasAlign input before continuing.");
        final Roi roi = job == null ? cloneRoi(image) : null;
        return new CapturedInput(image, job, roi, settingsFor(image, job));
    }

    private AnalysisJob currentJobOrNull() {
        try { return capture.get(); } catch (RuntimeException error) { return null; }
    }

    private CellsEngine.Settings settingsFor(final ImagePlus image, final AnalysisJob job) {
        if (image == null) throw new IllegalArgumentException("Choose an open image first.");
        if (image.getBitDepth() == 24) throw new IllegalArgumentException("Packed RGB images cannot train this detector. Choose the original 8-, 16- or 32-bit channel image.");
        final int channels = image.getNChannels();
        final int marker = selectedChannel(markerChannel, 1), nuclear = selectedChannel(nuclearChannel, marker);
        if (marker < 1 || marker > channels || nuclear < 1 || nuclear > channels)
            throw new IllegalArgumentException("The marker or nuclear channel is outside this image.");
        int first = number(firstZ), last = isThreeD() ? number(lastZ) : first;
        if (job != null) {
            final AnalysisSelection selected = job.selection();
            if (first < 1 || first > image.getNSlices()) first = selected.firstSlice();
            if (!isThreeD()) last = first;
        }
        if (first < 1 || last < first || last > image.getNSlices()) throw new IllegalArgumentException("Choose a valid source Z range.");
        if (isThreeD() && last <= first) throw new IllegalArgumentException("True 3D needs at least two source Z planes. Select a wider range or choose 2D.");
        if (number(frame) < 1 || number(frame) > image.getNFrames()) throw new IllegalArgumentException("Choose a valid source frame.");
        requirePhysicalCalibration(image.getCalibration(), isThreeD());
        final double minimum = ((Number) minDiameter.getValue()).doubleValue();
        final double maximum = ((Number) maxDiameter.getValue()).doubleValue();
        if (!(minimum > 0) || !(maximum > minimum)) throw new IllegalArgumentException("The maximum cell diameter must be greater than the positive minimum.");
        return new CellsEngine.Settings(marker, nuclear, first, last, number(frame), minimum, maximum);
    }

    private static void requirePhysicalCalibration(final Calibration calibration, final boolean threeD) {
        final double x = micronsPerUnit(calibration.getXUnit()) * calibration.pixelWidth;
        final double y = micronsPerUnit(calibration.getYUnit()) * calibration.pixelHeight;
        if (!Double.isFinite(x) || x <= 0 || !Double.isFinite(y) || y <= 0)
            throw new IllegalArgumentException("Set the image's physical X and Y pixel calibration before using cell diameter bounds in µm.");
        if (threeD) {
            final double z = micronsPerUnit(calibration.getZUnit()) * calibration.pixelDepth;
            if (!Double.isFinite(z) || z <= 0)
                throw new IllegalArgumentException("True 3D needs a measured physical Z spacing and unit in the image calibration.");
        }
    }

    private static double micronsPerUnit(final String unit) {
        final String normalized = unit == null ? "" : unit.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("μ", "µ").replace("micro", "µ");
        return switch (normalized) {
            case "µm", "um", "micron", "microns", "µmeter", "µmeters", "µmetre", "µmetres" -> 1.0;
            case "nm", "nanometer", "nanometers" -> .001;
            case "mm", "millimeter", "millimeters" -> 1_000.0;
            case "cm", "centimeter", "centimeters" -> 10_000.0;
            case "m", "meter", "meters" -> 1_000_000.0;
            default -> Double.NaN;
        };
    }

    private List<Edit> captureEdits(final boolean training) {
        final Map<Integer, EditState> states = edits(training);
        final List<Edit> captured = new ArrayList<>();
        for (final CellsEngine.Candidate candidate : candidates(training)) {
            final EditState state = states.get(candidate.id());
            final Decision decision = state == null ? Decision.AUTO : state.decision;
            final boolean skipped = state != null && state.skipBody;
            final int[] body = state != null && state.bodyChanged && state.body != null ? state.body.stream().toArray() : null;
            captured.add(new Edit(candidate, decision, skipped, body));
        }
        return List.copyOf(captured);
    }

    private Map<Integer, Edit> materializeEdits(final boolean training) {
        final Map<Integer, Edit> result = new LinkedHashMap<>();
        final Map<Integer, EditState> states = edits(training);
        for (final CellsEngine.Candidate candidate : candidates(training)) {
            final EditState state = states.get(candidate.id());
            if (state == null) continue;
            result.put(candidate.id(), new Edit(candidate, state.decision,
                    state.skipBody, state.bodyChanged && state.body != null ? state.body.stream().toArray() : null));
        }
        return result;
    }

    private static final class EditState {
        private Decision decision = Decision.AUTO;
        private boolean skipBody;
        private BitSet body;
        private boolean bodyChanged;
    }

    private record CapturedInput(ImagePlus image, AnalysisJob job, Roi roi, CellsEngine.Settings settings) { }

    private List<CellsEngine.Candidate> candidates(final boolean training) { return training ? trainingCandidates : runCandidates; }
    private Map<Integer, EditState> edits(final boolean training) { return training ? trainingEdits : runEdits; }
    private CellsEngine.Candidate selectedCandidate(final boolean training) { return findCandidate(training, selectedId(training)); }
    private CellsEngine.Candidate findCandidate(final boolean training, final int id) { return candidates(training).stream().filter(c -> c.id() == id).findFirst().orElse(null); }
    private int selectedId(final boolean training) { return training ? selectedTrainingId : selectedRunId; }
    private int nextCandidateId(final boolean training) { return candidates(training).stream().mapToInt(CellsEngine.Candidate::id).max().orElse(0) + 1; }
    private ImagePlus activeImage(final boolean training) { return selectedImage(); }
    private ImagePlus selectedImage() { final ImageChoice choice = (ImageChoice) fieldPicker.getSelectedItem(); return choice == null ? initialImage : choice.image(); }
    private Profile selectedProfile() { return (Profile) profilePicker.getSelectedItem(); }
    private boolean isThreeD() { return dimension.getSelectedItem() == DimensionMode.STACK; }

    private void validateProfile(final Profile profile, final ImagePlus image, final CellsEngine.Settings settings) {
        validateProfile(profile, image, settings, isThreeD());
    }

    private static void validateProfile(final Profile profile, final ImagePlus image, final CellsEngine.Settings settings, final boolean threeD) {
        if (profile.threeD() != threeD) throw new IllegalArgumentException("This detector is " + (profile.threeD() ? "3D" : "2D") + ". Match the selected input dimensionality before previewing.");
        if (profile.markerChannel() > image.getNChannels() || profile.nuclearChannel() > image.getNChannels())
            throw new IllegalArgumentException("This image does not have the saved detector's marker and nuclear channels.");
        if (settings.markerChannel() != profile.markerChannel() || settings.nuclearChannel() != profile.nuclearChannel())
            throw new IllegalArgumentException("Select the saved detector's marker and nuclear channels before running.");
        if (Double.compare(profile.minDiameter(), settings.minDiameterMicrons()) != 0 || Double.compare(profile.maxDiameter(), settings.maxDiameterMicrons()) != 0)
            throw new IllegalArgumentException("Match the saved detector's cell diameter bounds before running.");
    }

    private int[] selectedMeasurementChannels(final ImagePlus image) {
        final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
        for (final JCheckBox check : currentMeasurementChannels) if (check.isSelected()) {
            final String name = check.getName(); selected.add(Integer.parseInt(name.substring("cellsMeasureChannel".length())));
        }
        return selected.stream().filter(c -> c >= 1 && c <= image.getNChannels()).mapToInt(Integer::intValue).toArray();
    }

    private static int[] channelsFor(final ImagePlus image, final int[] channels) {
        return java.util.Arrays.stream(channels).filter(c -> c >= 1 && c <= image.getNChannels()).distinct().toArray();
    }

    private static Roi cloneRoi(final ImagePlus image) { final Roi roi = image == null ? null : image.getRoi(); return roi == null ? null : (Roi) roi.clone(); }

    private static RoiSnapshot snapshotRoi(final Roi roi) {
        return roi == null ? new RoiSnapshot(null, 0, 0, 0)
                : new RoiSnapshot(RoiEncoder.saveAsByteArray(roi), roi.getCPosition(), roi.getZPosition(), roi.getTPosition());
    }

    private static boolean sameRoi(final RoiSnapshot previous, final Roi current) {
        if (previous == null) return false;
        final RoiSnapshot next = snapshotRoi(current);
        return previous.c() == next.c() && previous.z() == next.z() && previous.t() == next.t()
                && java.util.Arrays.equals(previous.encoded(), next.encoded());
    }

    private static boolean sameScope(final AnalysisJob previous, final AnalysisJob next) {
        if (previous == null || next == null) return previous == next;
        return previous.source().equals(next.source()) && previous.sectionId().equals(next.sectionId())
                && previous.sourceContext().equals(next.sourceContext()) && previous.regions().equals(next.regions())
                && previous.roiRevision() == next.roiRevision() && previous.alignmentRevision() == next.alignmentRevision()
                && previous.alignmentAccepted() == next.alignmentAccepted() && previous.selection().equals(next.selection());
    }

    private void setChannel(final JComboBox<ChannelChoice> combo, final int channel) {
        for (int i = 0; i < combo.getItemCount(); i++) if (combo.getItemAt(i).channel() == channel) { combo.setSelectedIndex(i); return; }
    }

    private static int selectedChannel(final JComboBox<ChannelChoice> combo, final int fallback) {
        final ChannelChoice choice = (ChannelChoice) combo.getSelectedItem(); return choice == null ? fallback : choice.channel();
    }

    private static String channelName(final Object value) { return value == null ? "no marker channel" : value.toString(); }

    private static String channelLabel(final ImagePlus image, final int channel) {
        try {
            final int index = image.getStackIndex(channel, 1, 1);
            final String raw = image.getStack().getSliceLabel(index);
            if (raw != null && !raw.isBlank() && !raw.matches("(?i)c?\\d+")) return raw.trim();
        } catch (RuntimeException ignored) { }
        return "Channel " + channel;
    }

    private static String safeTitle(final ImagePlus image) { return image == null || image.getTitle() == null || image.getTitle().isBlank() ? "Open image" : image.getTitle(); }

    private static String calibrationSummary(final Calibration calibration) {
        if (calibration == null || !Double.isFinite(calibration.pixelWidth) || !Double.isFinite(calibration.pixelHeight)
                || calibration.pixelWidth <= 0 || calibration.pixelHeight <= 0) return "unknown; verify scale before using µm bounds";
        return String.format(java.util.Locale.ROOT, "%.4g × %.4g %s per pixel", calibration.pixelWidth, calibration.pixelHeight, calibration.getUnit());
    }

    private static void setSpinnerRange(final JSpinner spinner, final int minimum, final int maximum) {
        if (!(spinner.getModel() instanceof SpinnerNumberModel model)) return;
        final int low = Math.max(1, minimum), high = Math.max(low, maximum);
        model.setMinimum(low); model.setMaximum(high);
        final int value = ((Number) spinner.getValue()).intValue(); spinner.setValue(Math.max(low, Math.min(high, value)));
    }

    private static int number(final JSpinner spinner) { return ((Number) spinner.getValue()).intValue(); }

    private static String profileLabel(final Profile profile) {
        return profile.name() + " · v" + profile.version() + " · " + profile.marker() + " · " + (profile.threeD() ? "3D" : "2D") + (profile.starter() ? " · starter" : "");
    }

    private static String decisionLabel(final Decision decision) {
        return switch (decision) { case AUTO -> "Suggested"; case CELL -> "Cell"; case REJECT -> "Rejected"; case UNSURE -> "Unsure"; };
    }

    private static DefaultTableModel candidateModel() {
        return new DefaultTableModel(new Object[]{"ID", "Detector", "Review", "Z", "Score", "Note"}, 0) {
            @Override public boolean isCellEditable(final int row, final int column) { return false; }
        };
    }

    private static JTable table(final TableModel model, final String name) {
        final JTable table = new JTable(model); table.setName(name); table.setRowHeight(23); table.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        return table;
    }

    private static JTextField field(final String name, final String value) { final JTextField field = new JTextField(value, 16); field.setName(name); return field; }
    private static JButton button(final String label, final String name) { final JButton button = new JButton(label); button.setName(name); return button; }
    private static JButton button(final String label, final String name, final Runnable action) {
        final JButton button = button(label, name); button.addActionListener(event -> action.run()); return button;
    }
    private static JPanel labelled(final String label, final java.awt.Component component) {
        final JPanel row = new JPanel(new BorderLayout(5, 3)); row.add(new JLabel(label), BorderLayout.NORTH); row.add(component, BorderLayout.CENTER); return row;
    }
    private static void addPreferredRow(final JPanel parent, final javax.swing.JComponent component) {
        keepPreferredHeight(component);
        parent.add(component);
        parent.add(javax.swing.Box.createVerticalStrut(5));
    }
    private static void keepPreferredHeight(final javax.swing.JComponent component) {
        final Dimension preferred = component.getPreferredSize();
        component.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(1, preferred.height)));
        component.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
    }
    private static JTextArea text(final String value) { final JTextArea area = new JTextArea(value); area.setEditable(false); area.setLineWrap(true); area.setWrapStyleWord(true); area.setOpaque(false); return area; }

    private Path choose(final boolean directory, final boolean saving, final String title) {
        if (pathSelection != null) return pathSelection.choose(directory, saving, title);
        final JFileChooser chooser = new JFileChooser(); chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(directory ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
        final int choice = saving ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        return choice == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    private static String rootMessage(final Throwable error) {
        Throwable current = error; while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current.getMessage() == null ? current.toString() : current.getMessage();
    }

    @Override public void close() {
        closed = true; generation++; cancelWork();
        if (previewWorker != null) previewWorker.cancel(true);
        previewCache.clear();
    }
}
