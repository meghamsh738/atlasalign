package org.atlasalign.plugin.batch;

import ij.ImagePlus;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.GridBagConstraints;
import java.awt.Insets;
import java.awt.Frame;
import java.awt.Window;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JSplitPane;
import javax.swing.Scrollable;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListSelectionModel;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.border.TitledBorder;
import org.atlasalign.plugin.ReviewAlignmentCommand;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.review.WorkflowHelp;
import org.atlasalign.plugin.review.ManualRoiSessionStore;
import org.atlasalign.plugin.export.ExportCancellationToken;
import org.atlasalign.plugin.export.ExportCancelledException;
import org.scijava.command.CommandService;
import org.atlasalign.application.SlideSectionSuggester;

/** Guided queue UI for section markers, independent reviews, and selected exports. */
final class WholeSlideBatchPanel extends JPanel {

    private final BatchProjectSession project;
    private final BatchLaunchSettings settings;
    private final CommandService commands;
    private final DefaultListModel<BatchReviewItem> listModel =
            new DefaultListModel<>();
    private final JList<BatchReviewItem> queue = new JList<>(listModel);
    private final DefaultListModel<SlideSectionProposal> proposalModel =
            new DefaultListModel<>();
    private final JPanel exportSectionChecks = new JPanel(
            new java.awt.GridLayout(0, 1, 0, 2));
    private final JList<SlideSectionProposal> proposalQueue =
            new JList<>(proposalModel);
    private final JTextField sectionName = new JTextField(20);
    private final JSpinner coronalLevel = new JSpinner(
            new SpinnerNumberModel(264, 0, 527, 1));
    private final JTextArea source = text("");
    private final JTextArea bounds = text("");
    private final JTextArea sectionProgress = text("");
    private final JTextArea status = text("Ready");
    private final JLabel queueHeader = new JLabel();
    private final JLabel exportSelectionHeader = new JLabel();
    private final JButton open = new JButton("Open selected review");
    private final JButton prepareCounts = new JButton("Hippocampal counts…");
    private final JButton manualRegion = new JButton("Place atlas region…");
    private final JButton openNext = new JButton("Open next pending");
    private final JButton complete = new JButton("Mark complete");
    private final JButton batchExport = new JButton(
            "Export checked sections…");
    private final JButton cancelBatchExport = new JButton("Cancel export");
    private final JButton markStep = new JButton("1  Mark section crops");
    private final JButton reviewStep = new JButton("2  Review section");
    private final JButton exportStep = new JButton("3  Export checked sections");
    private final JButton replacementMarker = new JButton(
            "Mark replacement bounds…");
    private final JButton savePreset = new JButton("Save review as preset…");
    private final JButton applyPreset = new JButton("Apply preset to selected");
    private final JButton suggestSections = new JButton("Suggest section markers");
    private final JButton cancelSuggestions = new JButton("Cancel suggestions");
    private final JButton acceptProposals = new JButton("Accept proposals");
    private final JButton removeMarkers = new JButton("Remove markers");
    private final JButton commitSplit = new JButton("Apply split");
    private final JButton undoMarkerEdit = new JButton("Undo marker edit");
    private final JButton redoMarkerEdit = new JButton("Redo marker edit");
    private final JButton saveSectionSettings = new JButton("Save name / AP level");
    private final JButton moveSectionUp = new JButton("Move up");
    private final JButton moveSectionDown = new JButton("Move down");
    private final JComboBox<SlideSectionSuggester.Polarity> polarity =
            new JComboBox<>(SlideSectionSuggester.Polarity.values());
    private final JSpinner minimumSourceArea = new JSpinner(
            new SpinnerNumberModel(10_000L, 1L, 1_000_000_000L, 1_000L));
    private final JComboBox<Integer> suggestionChannel = new JComboBox<>();
    private final JComboBox<BatchReviewPreset> presetChooser =
            new JComboBox<>();
    private final Set<String> selectedExportSectionIds = new LinkedHashSet<>();
    private final Map<String, ImagePlus> openSectionImages = new HashMap<>();
    private final SectionPreviewPanel preview = new SectionPreviewPanel();
    private final WholeSlideOverviewPanel overview;
    private JSplitPane mainSplit;
    private JSplitPane sectionLists;
    private int lastMainSplitWidth = -1;
    private JScrollPane inspectorScroll;
    private TitledBorder acceptedListBorder;
    private TitledBorder proposalListBorder;
    private String inspectedSectionId;
    private String replacementTargetSectionId;
    private boolean openingOrExporting;
    private boolean batchExportRunning;
    private boolean closed;
    private boolean updating;
    private boolean proposalSelectionTouched;
    private SwingWorker<SlideSectionSuggester.Result, Void> suggestionWorker;
    private long suggestionGeneration;
    private long batchExportGeneration;
    private SwingWorker<BatchManualRoiExporter.Result, String> batchExportWorker;
    private ExportCancellationToken batchExportCancellation;
    private List<String> batchExportTargetSectionIds = List.of();
    private String splitTargetId;
    private List<List<org.atlasalign.core.Point2D>> splitParts = List.of();
    private List<org.atlasalign.core.Point2D> splitSourceVertices = List.of();
    private record DetectedSlidePreview(BatchSourceContext source, int channel, int z, int time, BufferedImage image) {
        boolean matches(final BatchSourceContext context, final int selectedChannel) {
            return source == context && selectedChannel == channel && source.source().getZ() == z && source.source().getT() == time;
        }
    }
    private DetectedSlidePreview detectedSlidePreview;
    private SlideSectionSuggester.Result lastSuggestionResult;

    WholeSlideBatchPanel(
            final BatchProjectSession project,
            final BatchLaunchSettings settings,
            final CommandService commands) {
        super(new BorderLayout(8, 8));
        this.project = Objects.requireNonNull(project, "project");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.commands = Objects.requireNonNull(commands, "commands");
        overview = new WholeSlideOverviewPanel(this::selectFromOverview);
        if (!project.items().isEmpty()) {
            // Pending-proposal inspection must not erase the default accepted
            // export choice. Export targets are accepted-section IDs, separate
            // from whichever section or proposal is active in the UI.
            selectedExportSectionIds.add(project.selected().section().id());
        }
        overview.setMarkerCompletedListener(this::markerCompleted);
        overview.setProposalSelectionListener(this::selectProposalFromOverview);
        overview.setMarkerEditCompletedListener(this::proposalEdited,
                this::acceptedSectionEdited);
        overview.setSplitLineCompletedListener(this::prepareSplitPreview);
        setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        buildUi();
        project.addListener(this::projectChanged);
        refresh();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        closed = false;
        refresh();
    }

    @Override
    public void doLayout() {
        if (sectionLists != null) {
            // Keep the two queues bounded while returning vertical space to
            // the canvas and first-use inspector actions at compact sizes.
            final int queueHeight = Math.max(108,
                    Math.min(170, getHeight() / 6));
            sectionLists.setPreferredSize(new Dimension(350, queueHeight));
        }
        super.doLayout();
        if (mainSplit != null && mainSplit.getWidth() > 0
                && mainSplit.getWidth() != lastMainSplitWidth) {
            // Keep the overview large when the panel grows after its initial
            // compact layout.
            mainSplit.setDividerLocation((int) Math.round(
                    mainSplit.getWidth() * 0.59));
            lastMainSplitWidth = mainSplit.getWidth();
            mainSplit.doLayout();
        }
    }

    @Override
    public void removeNotify() {
        closed = true;
        batchExportGeneration++;
        if (batchExportCancellation != null) {
            batchExportCancellation.requestCancellation();
        }
        updateBatchExportCancelAction();
        cancelSuggestionWorker(false);
        super.removeNotify();
    }

    private void buildUi() {
        final JPanel header = new JPanel(new BorderLayout(0, 2));
        queueHeader.setName("batchQueueSummary");
        queueHeader.setFont(queueHeader.getFont().deriveFont(Font.BOLD));
        header.add(queueHeader, BorderLayout.NORTH);
        final JTextArea intro = text(
                "Markers set crop bounds only. Draw anatomical ROIs in section review; pending proposals are not export targets.");
        intro.setRows(1);
        header.add(intro, BorderLayout.CENTER);
        final JPanel workflow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        markStep.setName("batchWorkflowMark");
        reviewStep.setName("batchWorkflowReview");
        exportStep.setName("batchWorkflowExport");
        markStep.addActionListener(event -> {
            overview.setMarkingEnabled(true);
            status.setText("Draw a section marker to set its review-crop bounds. Create anatomical ROIs inside section review.");
        });
        reviewStep.setToolTipText("Use the selected crop to start alignment, or open an existing section review.");
        reviewStep.addActionListener(event -> {
            overview.setMarkingEnabled(false);
            openSelected();
        });
        exportStep.addActionListener(event -> {
            overview.setMarkingEnabled(false);
            exportSelectedManualRois();
        });
        workflow.add(markStep);
        workflow.add(reviewStep);
        workflow.add(exportStep);
        workflow.add(WorkflowHelp.link(this, "slide-marking"));
        suggestionChannel.setName("batchSuggestionChannel");
        polarity.setName("batchSuggestionPolarity");
        minimumSourceArea.setName("batchSuggestionMinimumArea");
        polarity.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    final JList<?> list,
                    final Object value,
                    final int index,
                    final boolean selected,
                    final boolean focus) {
                final String label = value instanceof SlideSectionSuggester.Polarity item
                        ? item.displayName() : "";
                return super.getListCellRendererComponent(list, label, index,
                        selected, focus);
            }
        });
        suggestionChannel.addActionListener(event -> saveSuggestionRulesFromControls());
        polarity.addActionListener(event -> saveSuggestionRulesFromControls());
        minimumSourceArea.addChangeListener(event -> saveSuggestionRulesFromControls());
        suggestSections.setName("batchSuggestSections");
        cancelSuggestions.setName("batchCancelSuggestions");
        suggestSections.addActionListener(event -> runSuggestions());
        cancelSuggestions.addActionListener(event -> cancelSuggestions());
        // FlowLayout wraps children but still reports a single-row preferred
        // height. Separate rows keep the suggestion actions reachable on macOS
        // and at the minimum supported window width.
        final JPanel suggestionOptions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        suggestionOptions.add(new JLabel("Suggest channel"));
        suggestionOptions.add(suggestionChannel);
        suggestionOptions.add(polarity);
        suggestionOptions.add(new JLabel("Minimum area (source px²)"));
        suggestionOptions.add(minimumSourceArea);
        final JPanel suggestionActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        suggestionActions.add(suggestSections);
        suggestionActions.add(cancelSuggestions);
        final JPanel workflowRows = new JPanel(new java.awt.GridLayout(0, 1, 0, 3));
        workflowRows.add(workflow);
        workflowRows.add(suggestionOptions);
        workflowRows.add(suggestionActions);
        header.add(workflowRows, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        overview.setMarkingEnabled(false);

        queue.setName("batchSectionQueue");
        queue.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        queue.setVisibleRowCount(7);
        queue.setCellRenderer(new QueueRenderer());
        queue.getAccessibleContext().setAccessibleName(
                "Accepted sections multi-select queue");
        queue.getAccessibleContext().setAccessibleDescription(
                "Select accepted sections for review presets or marker actions. "
                        + "Export inclusion is controlled by the separate checkboxes below.");
        queue.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !updating) {
                final int selectedIndex = queue.getLeadSelectionIndex();
                if (selectedIndex >= 0 && selectedIndex < project.items().size()
                        && queue.isSelectedIndex(selectedIndex)) {
                    project.select(selectedIndex);
                }
                updateSelectionTargetButtons();
            }
        });
        final JScrollPane scroll = new JScrollPane(queue);
        scroll.setPreferredSize(new Dimension(460, 230));
        scroll.setMinimumSize(new Dimension(220, 35));

        proposalQueue.setName("batchPendingProposalQueue");
        proposalQueue.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        proposalQueue.setVisibleRowCount(5);
        proposalQueue.setCellRenderer(new ProposalRenderer());
        proposalQueue.getAccessibleContext().setAccessibleName(
                "Pending section proposals");
        proposalQueue.getAccessibleContext().setAccessibleDescription(
                "Pending proposals are not review sections and are never included in export until accepted.");
        proposalQueue.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !updating) {
                proposalSelectionTouched = true;
                final int index = proposalQueue.getLeadSelectionIndex();
                if (index >= 0 && index < proposalModel.size()
                        && proposalQueue.isSelectedIndex(index)) {
                    project.selectProposal(proposalModel.get(index).id());
                }
                updateSelectionTargetButtons();
            }
        });
        final JScrollPane proposalScroll = new JScrollPane(proposalQueue);
        proposalScroll.setPreferredSize(new Dimension(460, 170));
        proposalScroll.setMinimumSize(new Dimension(220, 35));
        final JPanel acceptedList = new JPanel(new BorderLayout());
        acceptedListBorder = BorderFactory.createTitledBorder(
                "Sections — select review-preset targets");
        acceptedList.setBorder(acceptedListBorder);
        acceptedList.add(scroll, BorderLayout.CENTER);
        final JPanel pendingList = new JPanel(new BorderLayout());
        proposalListBorder = BorderFactory.createTitledBorder(
                "Pending proposals — accept explicitly");
        pendingList.setBorder(proposalListBorder);
        pendingList.add(proposalScroll, BorderLayout.CENTER);
        sectionLists = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                acceptedList, pendingList);
        final JSplitPane lists = sectionLists;
        lists.setName("batchSectionProposalSplit");
        lists.setResizeWeight(0.58);
        lists.setContinuousLayout(true);
        lists.setBorder(null);
        lists.setDividerLocation(62);

        final JPanel inspector = new InspectorPanel();
        inspector.setName("batchSectionInspector");
        inspector.setBorder(BorderFactory.createTitledBorder(
                "Active proposal or section"));
        addInspectorRow(inspector, open);
        prepareCounts.setName("batchPrepareRegionalCounts");
        prepareCounts.setToolTipText("Choose an Iba1 preset and prepare the selected sections for review.");
        prepareCounts.addActionListener(event -> prepareRegionalCounts());
        manualRegion.setName("batchManualAtlasRegion");
        manualRegion.addActionListener(event -> openSelected(true));
        addInspectorRow(inspector, openNext);
        addInspectorRow(inspector, preview);
        addInspectorRow(inspector, prepareCounts);
        addInspectorRow(inspector, manualRegion);
        final JPanel exportSelection = new JPanel(new BorderLayout(4, 3));
        exportSelection.setName("batchExportSelection");
        exportSelection.setBorder(BorderFactory.createTitledBorder(
                "Export reviewed anatomical ROIs"));
        exportSelectionHeader.setName("batchExportSelectionSummary");
        exportSelection.add(exportSelectionHeader, BorderLayout.NORTH);
        exportSelection.add(exportSectionChecks, BorderLayout.CENTER);
        exportSelection.add(batchExport, BorderLayout.SOUTH);
        addInspectorRow(inspector, exportSelection);
        addInspectorRow(inspector, new JLabel("Name"));
        sectionName.setName("batchSectionName");
        addInspectorRow(inspector, sectionName);
        addInspectorRow(inspector, new JLabel("Starting Allen AP level (0–527)"));
        coronalLevel.setName("batchSectionCoronalLevel");
        addInspectorRow(inspector, coronalLevel);
        source.setRows(2);
        bounds.setRows(2);
        status.setRows(1);
        status.setName("batchQueueStatus");
        addInspectorRow(inspector, source);
        addInspectorRow(inspector, bounds);
        sectionProgress.setName("batchSectionProgress");
        sectionProgress.setRows(5);
        addInspectorRow(inspector, sectionProgress);
        acceptProposals.setName("batchAcceptSelectedProposals");
        acceptProposals.setToolTipText("Accept the selected proposals as section markers.");
        removeMarkers.setToolTipText("Remove the selected markers from this slide.");
        removeMarkers.setName("batchRemoveSelectedMarkers");
        commitSplit.setName("batchCommitSplit");
        undoMarkerEdit.setName("batchUndoMarkerEdit");
        redoMarkerEdit.setName("batchRedoMarkerEdit");
        acceptProposals.addActionListener(event -> acceptSelectedProposals());
        removeMarkers.addActionListener(event -> removeSelectedMarkers());
        commitSplit.addActionListener(event -> commitSplit());
        undoMarkerEdit.addActionListener(event -> {
            project.undoMarkerEdit();
            status.setText("Undid the last marker change.");
        });
        redoMarkerEdit.addActionListener(event -> {
            project.redoMarkerEdit();
            status.setText("Redid the marker change.");
        });
        overview.setProjectActions(List.of(acceptProposals, removeMarkers,
                commitSplit, undoMarkerEdit, redoMarkerEdit));
        addInspectorRow(inspector, text(
                "The starting level is an initial suggestion. Use Left/Right "
                        + "in the review to change the atlas plane."));

        replacementMarker.setName("batchCreateReplacement");
        replacementMarker.addActionListener(event -> armReplacementMarker());
        addInspectorRow(inspector, replacementMarker);

        presetChooser.setName("batchReviewPresetChooser");
        presetChooser.setRenderer(new PresetRenderer());
        addInspectorRow(inspector, presetChooser);
        savePreset.setName("batchSavePreset");
        applyPreset.setName("batchApplyPreset");
        savePreset.addActionListener(event -> saveSelectedReviewAsPreset());
        applyPreset.addActionListener(event -> applyPresetToSelection());
        addInspectorRow(inspector, savePreset);
        addInspectorRow(inspector, applyPreset);
        addInspectorRow(inspector, WorkflowHelp.firstUseHint("slide-marking",
                "Mark slide sections first. Each marker defines a crop; create anatomical ROIs in its own review."));

        saveSectionSettings.setName("batchSaveSectionSettings");
        saveSectionSettings.addActionListener(event -> saveSelectedSettings());
        addInspectorRow(inspector, saveSectionSettings);

        moveSectionUp.addActionListener(event -> project.moveSelected(-1));
        moveSectionDown.addActionListener(event -> project.moveSelected(1));
        addInspectorRow(inspector, row(moveSectionUp, moveSectionDown));

        open.setName("batchOpenSelected");
        openNext.setName("batchOpenNext");
        complete.setName("batchMarkComplete");
        batchExport.setName("batchExportAllManualRois"); // Stable test/accessibility hook; action is checked-section scoped.
        batchExport.setFont(batchExport.getFont().deriveFont(12f));
        batchExport.setMargin(new Insets(2, 3, 2, 3));
        cancelBatchExport.setName("batchCancelExport");
        cancelBatchExport.setVisible(false);
        cancelBatchExport.addActionListener(event -> requestBatchExportCancellation());
        open.addActionListener(event -> openSelected());
        openNext.addActionListener(event -> project.nextPendingIndex()
                .ifPresentOrElse(index -> {
                    project.select(index);
                    openSelected();
                }, () -> status.setText(
                        project.items().isEmpty()
                                ? "Accept a section proposal before opening a review."
                                : "No Pending or Needs-attention items remain")));
        complete.addActionListener(event -> {
            if (project.items().isEmpty()
                    || project.selectedProposal().isPresent()) return;
            final BatchSection section = project.selected().section();
            project.setStatus(section.id(), BatchReviewStatus.COMPLETE,
                    "Marked complete by reviewer");
        });
        batchExport.addActionListener(event -> exportSelectedManualRois());
        addInspectorRow(inspector, complete);
        addInspectorRow(inspector, text("Project autosave: " + project.projectFile()));
        final JPanel statusFooter = new JPanel(new BorderLayout(6, 0));
        statusFooter.add(org.atlasalign.plugin.ui.PluginBranding.withCredit(status),
                BorderLayout.CENTER);
        statusFooter.add(cancelBatchExport, BorderLayout.EAST);
        add(statusFooter, BorderLayout.SOUTH);
        final GridBagConstraints filler = new GridBagConstraints();
        filler.gridx = 0;
        filler.gridy = GridBagConstraints.RELATIVE;
        filler.weighty = 1;
        filler.weightx = 1;
        filler.fill = GridBagConstraints.BOTH;
        inspector.add(new JPanel(), filler);
        inspectorScroll = new JScrollPane(inspector,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        inspectorScroll.setName("batchInspectorScroll");
        inspectorScroll.setPreferredSize(new Dimension(350, 420));
        inspectorScroll.setMinimumSize(new Dimension(310, 180));
        inspectorScroll.getVerticalScrollBar().setUnitIncrement(16);

        exportSectionChecks.setName("batchExportSectionChecks");
        exportSectionChecks.getAccessibleContext().setAccessibleName(
                "Accepted sections included in export");
        final JPanel rightColumn = new JPanel(new BorderLayout(0, 4));
        rightColumn.setName("batchQueueAndDetails");
        rightColumn.add(lists, BorderLayout.NORTH);
        rightColumn.add(inspectorScroll, BorderLayout.CENTER);
        rightColumn.setMinimumSize(new Dimension(290, 200));
        rightColumn.setPreferredSize(new Dimension(350, 460));
        lists.setPreferredSize(new Dimension(350, 150));
        lists.setMinimumSize(new Dimension(260, 96));
        mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                overview, rightColumn);
        mainSplit.setName("batchQueueSplit");
        mainSplit.setResizeWeight(0.64);
        mainSplit.setContinuousLayout(true);
        mainSplit.setBorder(null);
        add(mainSplit, BorderLayout.CENTER);
        setPreferredSize(new Dimension(940, 620));
    }

    private void selectFromOverview(final int index) {
        if (index < 0 || index >= project.items().size()) {
            return;
        }
        updating = true;
        queue.setSelectedIndex(index);
        updating = false;
        project.select(index);
    }

    private void selectProposalFromOverview(final String proposalId) {
        final int index = java.util.stream.IntStream.range(0,
                project.proposals().size()).filter(position ->
                        project.proposals().get(position).id().equals(proposalId))
                .findFirst().orElse(-1);
        if (index < 0) return;
        updating = true;
        queue.clearSelection();
        updating = false;
        project.selectProposal(proposalId);
        proposalQueue.setSelectedIndex(index);
        proposalQueue.ensureIndexIsVisible(index);
    }

    void runSuggestions() {
        final BatchSourceContext context = selectedSourceContext();
        if (context == null) {
            status.setText("A verified whole-slide source is required before suggesting section markers.");
            return;
        }
        final int selectedChannel = suggestionChannel.getSelectedItem()
                instanceof Integer value ? value : 1;
        final SlideSectionSuggester.Polarity selectedPolarity =
                (SlideSectionSuggester.Polarity) polarity.getSelectedItem();
        final long minimumArea = ((Number) minimumSourceArea.getValue())
                .longValue();
        final SlideSuggestionRules rules;
        try {
            rules = new SlideSuggestionRules(selectedChannel,
                    selectedPolarity == null
                            ? SlideSectionSuggester.Polarity.AUTO
                            : selectedPolarity,
                    minimumArea);
            if (selectedChannel > context.source().getNChannels()) {
                throw new IllegalArgumentException(
                        "Suggestion channel is outside the whole-slide source");
            }
            project.setSuggestionRules(context.id(), rules);
        } catch (final RuntimeException invalid) {
            showError("Section suggestions not started", rootMessage(invalid));
            return;
        }
        cancelSuggestionWorker(false);
        final long generation = ++suggestionGeneration;
        final String expectedSha256 = context.verifiedSource().pixelSha256();
        suggestSections.setEnabled(false);
        cancelSuggestions.setEnabled(true);
        status.setText("Rendering an independent preview and calculating pending section proposals…");
        final SlideSectionSuggester suggester = new SlideSectionSuggester();
        final int z = context.source().getZ(), time = context.source().getT();
        suggestionWorker = new SwingWorker<>() {
            private BufferedImage preview;
            @Override
            protected SlideSectionSuggester.Result doInBackground() {
                preview = SectionPreviewPanel.renderWholeSlide(
                        context, selectedChannel, z, time, Math.min(
                                SlideSectionSuggester.MAX_PREVIEW_DIMENSION,
                                settings.maximumPreviewDimension()),
                        this::isCancelled);
                final int[] grayscale = grayscalePixels(preview,
                        this::isCancelled);
                final SlideSectionSuggester.Result result = suggester.suggest(
                        grayscale, preview.getWidth(), preview.getHeight(),
                        context.verifiedSource().metadata().width(),
                        context.verifiedSource().metadata().height(),
                        new SlideSectionSuggester.Settings(rules.polarity(),
                                rules.minimumSourceArea()),
                        this::isCancelled);
                if (isCancelled()) {
                    throw new java.util.concurrent.CancellationException();
                }
                if (!context.verifiedSource().equals(
                        new ImagePlusSourceImage(context.source()).snapshot())) {
                    throw new IllegalStateException(
                            "The whole-slide source changed while suggestions were being calculated");
                }
                return result;
            }

            @Override
            protected void done() {
                if (suggestionWorker != this || generation != suggestionGeneration) {
                    return;
                }
                suggestionWorker = null;
                try {
                    final SlideSectionSuggester.Result result = get();
                    detectedSlidePreview = new DetectedSlidePreview(context, selectedChannel, z, time, preview);
                    project.replaceAutomaticSuggestions(context.id(), result,
                            expectedSha256);
                    lastSuggestionResult = result;
                    status.setText(result.suggestions().size()
                            + (result.suggestions().size() == 1
                                    ? " pending section proposal. "
                                    : " pending section proposals. ")
                            + (result.suggestions().isEmpty() ? "" : "Select a marker, then choose Use this crop and align. ")
                            + result.diagnostic());
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    status.setText("Section suggestions were interrupted; existing proposals are retained.");
                } catch (final java.util.concurrent.CancellationException cancelled) {
                    status.setText("Section suggestion run cancelled; existing proposals are retained.");
                } catch (final ExecutionException | RuntimeException failure) {
                    showError("Section suggestions failed", rootMessage(failure));
                    status.setText("Suggestions failed; existing pending proposals are retained.");
                } finally {
                    refresh();
                }
            }
        };
        updateSuggestionControls();
        suggestionWorker.execute();
    }

    private void cancelSuggestions() {
        if (suggestionWorker == null) return;
        cancelSuggestionWorker(true);
        status.setText("Cancellation requested; existing pending proposals are retained.");
        updateSuggestionControls();
    }

    private void cancelSuggestionWorker(final boolean updateGeneration) {
        if (updateGeneration) suggestionGeneration++;
        final SwingWorker<SlideSectionSuggester.Result, Void> active =
                suggestionWorker;
        suggestionWorker = null;
        if (active != null) active.cancel(true);
    }

    private BatchSourceContext selectedSourceContext() {
        final SlideSectionProposal proposal = project.selectedProposal()
                .orElse(null);
        if (proposal != null) {
            return project.source(proposal.sourceId()).orElse(null);
        }
        if (!project.items().isEmpty()) {
            final BatchReviewItem selected = project.selected();
            final String id = BatchSourceContext.stableId(
                    selected.section().sourceName(), selected.verifiedSource());
            return project.source(id).orElse(null);
        }
        return project.primarySource().orElse(null);
    }

    private static int[] grayscalePixels(
            final BufferedImage image,
            final java.util.function.BooleanSupplier cancelled) {
        final int[] result = new int[Math.multiplyExact(image.getWidth(),
                image.getHeight())];
        int index = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            if (cancelled.getAsBoolean()) {
                throw new java.util.concurrent.CancellationException();
            }
            for (int x = 0; x < image.getWidth(); x++) {
                final int rgb = image.getRGB(x, y);
                final int red = (rgb >>> 16) & 0xff;
                final int green = (rgb >>> 8) & 0xff;
                final int blue = rgb & 0xff;
                result[index++] = Math.max(0, Math.min(255,
                        (int) Math.round(0.299 * red + 0.587 * green
                                + 0.114 * blue)));
            }
        }
        return result;
    }

    private List<String> checkedExportIdsInQueueOrder() {
        return project.items().stream().map(item -> item.section().id())
                .filter(selectedExportSectionIds::contains).toList();
    }

    List<String> checkedExportSectionIdsInReadingOrder() {
        return checkedExportIdsInQueueOrder();
    }

    private Set<String> selectedQueueSectionIds() {
        final Set<String> ids = new LinkedHashSet<>();
        for (final BatchReviewItem item : queue.getSelectedValuesList()) {
            ids.add(item.section().id());
        }
        return ids;
    }

    private boolean singleProposalSelected() {
        final var selected = proposalQueue.getSelectedValue();
        return proposalQueue.getSelectedIndices().length == 1 && selected != null
                && project.selectedProposal().filter(value -> value.id().equals(selected.id())).isPresent();
    }

    private void updateSelectionTargetButtons() {
        boolean pending = project.selectedProposal().isPresent();
        prepareCounts.setEnabled(!openingOrExporting && (pending ? !proposalQueue.isSelectionEmpty() : !queue.isSelectionEmpty()));
        manualRegion.setEnabled(!openingOrExporting && (pending ? singleProposalSelected()
                : queue.getSelectedIndices().length == 1 && project.checkpoint(queue.getSelectedValue()).isEmpty()
                  && !openSectionImages.containsKey(queue.getSelectedValue().section().id())));
        if (project.selectedProposal().isPresent()) {
            open.setEnabled(!openingOrExporting && singleProposalSelected());
            reviewStep.setEnabled(open.isEnabled());
        }
        applyPreset.setEnabled(!openingOrExporting
                && !project.presets().isEmpty()
                && queue.getSelectedIndices().length > 0);
        removeMarkers.setEnabled(!openingOrExporting
                && (proposalQueue.getSelectedIndices().length > 0
                        || queue.getSelectedIndices().length > 0));
        acceptProposals.setEnabled(!openingOrExporting
                && proposalQueue.getSelectedIndices().length > 0);
    }

    private void updateExportSelectionControls() {
        final Set<String> acceptedIds = project.items().stream()
                .map(item -> item.section().id())
                .collect(java.util.stream.Collectors.toSet());
        selectedExportSectionIds.retainAll(acceptedIds);
        exportSectionChecks.removeAll();
        int position = 1;
        for (final BatchReviewItem item : project.items()) {
            final BatchSection section = item.section();
            final String sectionId = section.id();
            final JCheckBox include = new JCheckBox(
                    "S" + position + "  " + section.name(),
                    selectedExportSectionIds.contains(sectionId));
            include.setName("batchExportSection-" + sectionId);
            include.setToolTipText("Include this accepted section's anatomical ROIs. "
                    + "Its marker defines the review crop only.");
            include.getAccessibleContext().setAccessibleName(
                    "Include section " + position + ", " + section.name()
                            + " in export");
            include.getAccessibleContext().setAccessibleDescription(
                    "Exports saved anatomical ROIs from this accepted section. "
                            + "Section markers define crop bounds and are not exported.");
            include.setEnabled(!openingOrExporting);
            include.addActionListener(event -> {
                if (include.isSelected()) {
                    selectedExportSectionIds.add(sectionId);
                } else {
                    selectedExportSectionIds.remove(sectionId);
                }
                updateExportSelectionSummary();
            });
            exportSectionChecks.add(include);
            position++;
        }
        exportSectionChecks.revalidate();
        exportSectionChecks.repaint();
        updateExportSelectionSummary();
    }

    private void updateExportSelectionSummary() {
        final int checkedCount = checkedExportIdsInQueueOrder().size();
        exportSelectionHeader.setText(checkedCount + (checkedCount == 1
                ? " accepted section checked"
                : " accepted sections checked"));
        batchExport.setText("Export checked sections (" + checkedCount + ")…");
        exportStep.setText("3  Export checked sections (" + checkedCount + ")…");
        batchExport.setEnabled(!openingOrExporting && checkedCount > 0);
        exportStep.setEnabled(!openingOrExporting && checkedCount > 0);
        for (final Component component : exportSectionChecks.getComponents()) {
            component.setEnabled(!openingOrExporting);
        }
        final int sectionCount = project.items().size();
        queueHeader.setText(sectionCount
                + (sectionCount == 1 ? " accepted section" : " accepted sections")
                + " • " + project.proposals().size() + " pending proposal(s)"
                + " • " + activeSelectionSummary()
                + " • " + checkedCount + " checked for export"
                + (sectionCount == 0 ? " • select one marker to align" : ""));
    }

    private String activeSelectionSummary() {
        final SlideSectionProposal proposal = project.selectedProposal()
                .orElse(null);
        if (proposal != null) {
            final int index = project.proposals().indexOf(proposal);
            return "Active: P" + (index + 1) + " " + proposal.name();
        }
        if (project.items().isEmpty()) {
            return "Active: none";
        }
        final int index = project.selectedIndex();
        return "Active: S" + (index + 1) + " "
                + project.items().get(index).section().name();
    }

    private void markerCompleted(
            final String sourceId,
            final List<org.atlasalign.core.Point2D> vertices) {
        try {
            final String replacementId = replacementTargetSectionId;
            if (replacementId != null) {
                final BatchReviewItem original = project.items().get(
                        project.indexOfSectionId(replacementId));
                final String originalSourceId = BatchSourceContext.stableId(
                        original.section().sourceName(), original.verifiedSource());
                if (!sourceId.equals(originalSourceId)) {
                    throw new IllegalArgumentException(
                            "Draw the replacement on the original source image");
                }
            }
            final String name = replacementId == null
                    ? "Manual marker " + (project.proposals().size() + 1)
                    : project.items().get(project.indexOfSectionId(replacementId))
                            .section().name() + " replacement bounds";
            final SlideSectionProposal created = project.addManualProposal(
                    sourceId, name, vertices, replacementId);
            replacementTargetSectionId = null;
            overview.setMarkingEnabled(replacementId == null);
            status.setText(replacementId == null
                    ? created.name() + " added as a pending proposal; accept it to create a review section."
                    : "Replacement bounds are pending. The original review and checkpoint remain available.");
            refresh();
        } catch (final RuntimeException invalid) {
            showError("Section marker not saved", rootMessage(invalid));
        }
    }

    private void proposalEdited(
            final String proposalId,
            final List<org.atlasalign.core.Point2D> vertices) {
        try {
            final boolean invalidatesSplit = proposalId.equals(splitTargetId);
            project.editProposal(proposalId, vertices);
            status.setText(invalidatesSplit
                    ? "Split preview cleared because the marker changed. Draw a new split line to preview the current bounds."
                    : "Pending proposal marker updated.");
        } catch (final RuntimeException invalid) {
            showError("Marker edit not saved", rootMessage(invalid));
        }
    }

    private void acceptedSectionEdited(
            final String sectionId,
            final List<org.atlasalign.core.Point2D> vertices) {
        try {
            final BatchReviewItem item = project.items().get(
                    project.indexOfSectionId(sectionId));
            final String sourceId = BatchSourceContext.stableId(
                    item.section().sourceName(), item.verifiedSource());
            project.addManualProposal(sourceId,
                    item.section().name() + " replacement bounds",
                    vertices, sectionId);
            status.setText("Replacement bounds are pending. The existing section and checkpoint remain available.");
        } catch (final RuntimeException invalid) {
            showError("Replacement marker not saved", rootMessage(invalid));
        }
    }

    private void prepareSplitPreview(
            final String markerId,
            final List<org.atlasalign.core.Point2D> line) {
        try {
            final List<org.atlasalign.core.Point2D> vertices;
            final int width;
            final int height;
            final boolean proposal = project.proposals().stream().anyMatch(
                    value -> value.id().equals(markerId));
            if (proposal) {
                final SlideSectionProposal target = project.proposals().stream()
                        .filter(value -> value.id().equals(markerId))
                        .findFirst().orElseThrow();
                vertices = target.markerVertices();
                final BatchSourceContext context = project.source(target.sourceId())
                        .orElseThrow();
                width = context.verifiedSource().metadata().width();
                height = context.verifiedSource().metadata().height();
            } else {
                final BatchReviewItem target = project.items().get(
                        project.indexOfSectionId(markerId));
                vertices = target.section().markerVertices();
                width = target.section().sourceWidth();
                height = target.section().sourceHeight();
            }
            splitParts = BatchMarkerGeometry.splitByLine(vertices,
                    line.get(0), line.get(1), width, height);
            splitTargetId = markerId;
            splitSourceVertices = List.copyOf(vertices);
            overview.setSplitPreview(splitParts);
            commitSplit.setEnabled(true);
            status.setText("Two valid marker previews are shown. Review them, then commit the split.");
        } catch (final RuntimeException invalid) {
            splitTargetId = null;
            splitParts = List.of();
            splitSourceVertices = List.of();
            overview.setSplitPreview(List.of());
            commitSplit.setEnabled(false);
            showError("Split preview is invalid", rootMessage(invalid));
        }
    }

    private void commitSplit() {
        if (splitTargetId == null || splitParts.size() != 2) return;
        try {
            if (!splitSourceVertices.equals(markerVertices(splitTargetId))) {
                clearSplitPreview();
                status.setText("Split preview expired because the marker changed. Draw a new split line to preview the current bounds.");
                refresh();
                return;
            }
            if (project.proposals().stream().anyMatch(value ->
                    value.id().equals(splitTargetId))) {
                project.splitProposal(splitTargetId, splitParts);
            } else {
                project.splitAcceptedSection(splitTargetId, splitParts);
            }
            splitTargetId = null;
            splitParts = List.of();
            splitSourceVertices = List.of();
            overview.setSplitPreview(List.of());
            commitSplit.setEnabled(false);
            status.setText("Split committed as two pending proposals. Accept each explicitly.");
            refresh();
        } catch (final RuntimeException invalid) {
            showError("Split could not be committed", rootMessage(invalid));
        }
    }

    private void acceptSelectedProposals() {
        final List<String> ids = java.util.Arrays.stream(
                proposalQueue.getSelectedIndices())
                .filter(index -> index >= 0 && index < proposalModel.size())
                .mapToObj(index -> proposalModel.get(index).id()).toList();
        if (ids.isEmpty()) {
            status.setText("Select one or more pending proposals to accept.");
            return;
        }
        try {
            for (final String id : ids) {
                project.acceptProposal(id,
                        ((Number) coronalLevel.getValue()).intValue());
            }
            status.setText("Accepted " + ids.size()
                    + " selected proposal(s). They are now numbered by slide reading order.");
            refresh();
        } catch (final RuntimeException invalid) {
            showError("Proposal acceptance failed", rootMessage(invalid));
        }
    }

    private void removeSelectedMarkers() {
        try {
            final List<String> proposals = java.util.Arrays.stream(
                    proposalQueue.getSelectedIndices())
                    .filter(index -> index >= 0 && index < proposalModel.size())
                    .mapToObj(index -> proposalModel.get(index).id()).toList();
            if (!proposals.isEmpty()) {
                proposals.forEach(project::removeProposal);
                status.setText("Removed selected pending proposal(s).");
                refresh();
                return;
            }
            final List<String> sections = java.util.Arrays.stream(
                    queue.getSelectedIndices())
                    .filter(index -> index >= 0 && index < listModel.size())
                    .mapToObj(index -> listModel.get(index).section().id()).toList();
            if (sections.isEmpty()) {
                status.setText("Select pending proposals or unstarted sections to remove.");
                return;
            }
            validateRemovableSections(sections);
            sections.forEach(project::removeUnstartedSection);
            selectedExportSectionIds.removeAll(sections);
            status.setText("Removed selected unstarted section(s). Review checkpoints are retained.");
            refresh();
        } catch (final RuntimeException invalid) {
            showError("Marker removal stopped", rootMessage(invalid));
        }
    }

    private void validateRemovableSections(final List<String> sectionIds) {
        for (final String sectionId : sectionIds) {
            final BatchReviewItem item = project.items().stream()
                    .filter(value -> value.section().id().equals(sectionId))
                    .findFirst().orElseThrow(() -> new IllegalStateException(
                            "A selected section is no longer in the queue; no sections were removed"));
            if (item.section().status() != BatchReviewStatus.PENDING
                    || item.progress().checkpointPath() != null
                    || item.progress().roiRevision() >= 0) {
                throw new IllegalStateException(
                        "The selection includes a section with review progress or a checkpoint; no sections were removed. Keep it and create replacement bounds if needed");
            }
        }
    }

    private List<org.atlasalign.core.Point2D> markerVertices(
            final String markerId) {
        final SlideSectionProposal proposal = project.proposals().stream()
                .filter(value -> value.id().equals(markerId))
                .findFirst().orElse(null);
        if (proposal != null) return proposal.markerVertices();
        return project.items().stream()
                .filter(value -> value.section().id().equals(markerId))
                .map(value -> value.section().markerVertices())
                .findFirst().orElse(null);
    }

    private void clearSplitPreview() {
        splitTargetId = null;
        splitParts = List.of();
        splitSourceVertices = List.of();
        overview.setSplitPreview(List.of());
        commitSplit.setEnabled(false);
    }

    private void armReplacementMarker() {
        if (project.items().isEmpty() || project.selectedProposal().isPresent()) return;
        final BatchReviewItem selected = project.selected();
        replacementTargetSectionId = selected.section().id();
        overview.setMarkingEnabled(true);
        status.setText("Draw new bounds for " + selected.section().name()
                + ". This will create a replacement review and retain the original.");
    }

    private void saveSelectedReviewAsPreset() {
        if (project.items().isEmpty()
                || project.selectedProposal().isPresent()) return;
        final BatchReviewItem item = project.selected();
        final String name = JOptionPane.showInputDialog(this,
                "Preset name (scope and guide targets only; no ROI geometry):",
                "Review preset", JOptionPane.PLAIN_MESSAGE);
        if (name == null || name.isBlank()) {
            return;
        }
        savePreset.setEnabled(false);
        status.setText("Reading the selected section's saved review scope…");
        new SwingWorker<BatchReviewPreset, Void>() {
            @Override
            protected BatchReviewPreset doInBackground() throws Exception {
                return capturePreset(item, name.trim());
            }

            @Override
            protected void done() {
                savePreset.setEnabled(true);
                try {
                    final BatchReviewPreset preset = get();
                    project.savePreset(preset);
                    status.setText("Saved preset " + preset.name()
                            + " (scope and verified guide targets only)");
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showError("Preset not saved", "Reading the saved review was interrupted");
                } catch (final ExecutionException failure) {
                    showError("Preset not saved", rootMessage(failure));
                }
            }
        }.execute();
    }

    private BatchReviewPreset capturePreset(
            final BatchReviewItem item,
            final String name) throws Exception {
        final BatchSection section = item.section();
        final ImagePlus crop = new SectionImageExtractor().extract(item);
        final var cropSnapshot = new ImagePlusSourceImage(crop).snapshot();
        final ReviewerRoiSession.Snapshot rois;
        final RegistrationInput input;
        final ExportSelection selection;
        final Path checkpoint = project.checkpoint(item).orElse(null);
        if (checkpoint != null) {
            final var saved = new BatchReviewCheckpoint().read(checkpoint, item, crop);
            rois = saved.rois();
            input = saved.registrationInput();
            selection = saved.exportSelection();
        } else {
            final Path draft = BatchManualRoiExporter.draftFile(project, section);
            if (!Files.isRegularFile(draft)
                    && !Files.isRegularFile(ManualRoiSessionStore.scopedFile(draft))) {
                throw new IllegalStateException(
                        "Open and save this section review before saving a reusable preset");
            }
            input = ManualRoiSessionStore.recordedInput(draft).orElseThrow(() ->
                    new IllegalStateException(
                            "This legacy ROI draft has no recorded registration scope; open the review to pin C/Z/T first"));
            selection = ManualRoiSessionStore.recordedExportSelection(draft,
                    cropSnapshot.metadata());
            final Path availableDraft = Files.isRegularFile(
                    ManualRoiSessionStore.scopedFile(draft))
                    ? ManualRoiSessionStore.scopedFile(draft) : draft;
            rois = new ManualRoiSessionStore(availableDraft, section.id(),
                    section.width(), section.height(), cropSnapshot.pixelSha256())
                    .loadOrCreate().snapshot();
        }
        final Map<Integer, BatchRegionTarget> targets = new java.util.LinkedHashMap<>();
        for (final var roi : rois.rois()) {
            roi.guideLink().map(BatchRegionTarget::from).ifPresent(target ->
                    targets.putIfAbsent(target.regionId(), target));
        }
        return new BatchReviewPreset(name, input, selection.channels(),
                List.copyOf(targets.values()));
    }

    private void applyPresetToSelection() {
        final BatchReviewPreset preset = (BatchReviewPreset) presetChooser
                .getSelectedItem();
        if (preset == null) {
            status.setText("Save or select a review preset first");
            return;
        }
        final Set<String> targetIds = selectedQueueSectionIds();
        if (targetIds.isEmpty()) {
            status.setText("Select one or more accepted sections in the queue to apply a review preset");
            return;
        }
        final Set<String> protectedIds = new LinkedHashSet<>();
        for (final BatchReviewItem item : project.items()) {
            final Path draft = BatchManualRoiExporter.draftFile(project,
                    item.section());
            if (project.checkpoint(item).isPresent() || Files.isRegularFile(draft)
                    || Files.isRegularFile(ManualRoiSessionStore.scopedFile(draft))) {
                protectedIds.add(item.section().id());
            }
        }
        try {
            final BatchProjectSession.PresetApplicationResult result =
                    project.applyPresetToSections(preset.name(),
                            targetIds, protectedIds);
            final List<String> appliedNames = result.appliedSectionIds().stream()
                    .map(this::sectionName).toList();
            final List<String> exceptions = result.exceptions().entrySet().stream()
                    .map(entry -> sectionName(entry.getKey()) + ": " + entry.getValue())
                    .toList();
            status.setText("Applied " + result.appliedSectionIds().size()
                    + " section setting(s); exceptions " + result.exceptions().size());
            if (!exceptions.isEmpty()) {
                JOptionPane.showMessageDialog(this,
                        "Preset applied to: " + String.join(", ", appliedNames)
                                + "\n\nExplicit exceptions:\n"
                                + String.join("\n", exceptions),
                        "Preset compatibility", JOptionPane.INFORMATION_MESSAGE);
            }
        } catch (final RuntimeException invalid) {
            showError("Preset not applied", rootMessage(invalid));
        }
    }

    private String sectionName(final String id) {
        return project.items().stream().filter(item ->
                item.section().id().equals(id)).map(item ->
                        item.section().name()).findFirst().orElse(id);
    }

    private void navigateSection(final String sectionId, final int offset) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> navigateSection(sectionId, offset));
            return;
        }
        final int current;
        try {
            current = project.indexOfSectionId(sectionId);
        } catch (final IllegalArgumentException removed) {
            return;
        }
        final int target = current + offset;
        if (target < 0 || target >= project.items().size()) {
            return;
        }
        project.select(target);
        openSelected();
    }

    private boolean saveSelectedSettings() {
        if (project.items().isEmpty()
                || project.selectedProposal().isPresent()) {
            return false;
        }
        try {
            coronalLevel.commitEdit();
            final String name = sectionName.getText();
            final int level = ((Number) coronalLevel.getValue()).intValue();
            project.renameSelected(name);
            project.setSelectedCoronalLevel(level);
            status.setText("Section settings saved");
            return true;
        } catch (final RuntimeException | java.text.ParseException error) {
            showError("Section settings not saved", rootMessage(error));
            return false;
        }
    }

    private void openCountAlignment(String sectionId) {
        if (openingOrExporting || closed) return;
        var items = project.items();
        for (int index = 0; index < items.size(); index++) {
            if (items.get(index).section().id().equals(sectionId)) {
                selectFromOverview(index);
                openSelected();
                return;
            }
        }
    }

    private void prepareRegionalCounts() {
        boolean pending = project.selectedProposal().isPresent();
        var pendingIds = pending ? proposalQueue.getSelectedValuesList().stream().map(SlideSectionProposal::id).toList()
                : List.<String>of();
        var accepted = new java.util.ArrayList<BatchReviewItem>();
        if (!pending) accepted.addAll(queue.getSelectedValuesList());
        if (pendingIds.isEmpty() && accepted.isEmpty()) return;
        var chooser = new JFileChooser();
        chooser.setDialogTitle("Choose the Iba1 cell-counting preset for these sections");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            var preset = org.atlasalign.plugin.analysis.AnalysisFiles.load(
                    chooser.getSelectedFile().toPath(), "atlasalign-preset-envelope-v1",
                    org.atlasalign.plugin.analysis.DetectionPreset.class);
            if (preset.objectModel() == null || preset.mode() == org.atlasalign.application.analysis.AnalysisSelection.Mode.STACK_3D)
                throw new IllegalArgumentException("Choose a two-dimensional preset for individual cell bodies.");
            if (preset.channels().stream().noneMatch(c -> c.marker().replaceAll("[^A-Za-z0-9]", "").equalsIgnoreCase("Iba1")))
                throw new IllegalArgumentException("Choose a preset with its Iba1 channel identified.");
            coronalLevel.commitEdit();
            for (String id : pendingIds)
                accepted.add(project.acceptProposal(id, ((Number) coronalLevel.getValue()).intValue()));
            RegionalCountQueuePanel.showQueue(this, new BatchRegionalCounts(project, settings, preset), accepted, this::openCountAlignment);
        } catch (Exception failure) { showError("Could not start hippocampal counts", rootMessage(failure)); }
    }

    private void openSelected() { openSelected(false); }

    private void openSelected(boolean manual) {
        if (openingOrExporting) return;
        final var proposal = project.selectedProposal().orElse(null);
        final boolean alignCrop = proposal != null;
        if (alignCrop) {
            if (!singleProposalSelected()) return;
            try {
                coronalLevel.commitEdit();
                project.acceptProposal(proposal.id(), ((Number) coronalLevel.getValue()).intValue());
            } catch (final RuntimeException | java.text.ParseException invalid) {
                showError("Section crop could not be opened", rootMessage(invalid));
                return;
            }
        } else if (project.items().isEmpty()) {
            return;
        }
        if (!alignCrop && !saveSelectedSettings()) {
            return;
        }
        final BatchReviewItem item = project.selected();
        final BatchSection section = item.section();
        if (section.status() == BatchReviewStatus.OPENING) {
            return;
        }
        final ImagePlus existingImage = openSectionImages.get(section.id());
        final javax.swing.JFrame existing = existingImage == null ? null
                : BatchReviewNavigation.existingWindow(existingImage);
        if (existing != null) {
            raiseWindow(existing);
            status.setText(section.name() + " review is already open; returned to that window");
            return;
        }
        final RegistrationInput input;
        final ExportSelection pinnedExportSelection;
        final boolean initializePinnedDraft;
        try {
            if (project.checkpoint(item).isPresent()) {
                // The verified checkpoint owns C/Z/T and all geometry. It must never enter new-review intake.
                input = null;
                pinnedExportSelection = null;
                initializePinnedDraft = false;
            } else {
                final Path draftPath = BatchManualRoiExporter.draftFile(project, section);
                final boolean hasDraft = Files.isRegularFile(draftPath)
                        || Files.isRegularFile(ManualRoiSessionStore.scopedFile(draftPath));
                final var recorded = ManualRoiSessionStore.recordedInput(draftPath);
                if (recorded.isPresent()) {
                    input = recorded.orElseThrow();
                    pinnedExportSelection = ManualRoiSessionStore
                            .recordedExportSelection(draftPath,
                                    item.verifiedSource().metadata());
                    initializePinnedDraft = false;
                } else if (!hasDraft
                        && item.reviewSettings().registrationInput() != null) {
                    input = item.reviewSettings().registrationInput();
                    pinnedExportSelection = item.reviewSettings().exportSelection();
                    initializePinnedDraft = true;
                } else if (alignCrop && !hasDraft) {
                    final var metadata = item.verifiedSource().metadata();
                    final var rules = project.suggestionRules(proposal.sourceId());
                    input = new RegistrationInput(rules.channel(), item.source().getZ(), item.source().getT());
                    pinnedExportSelection = ExportSelection.allChannels(metadata, input.slice(), input.frame());
                    initializePinnedDraft = true;
                } else {
                    final var metadata = item.verifiedSource().metadata();
                    final JSpinner registrationChannel = new JSpinner(new SpinnerNumberModel(
                            Math.min(settings.registrationChannel(), metadata.channels()), 1, metadata.channels(), 1));
                    final JSpinner z = new JSpinner(new SpinnerNumberModel(1, 1, metadata.slices(), 1));
                    final JSpinner t = new JSpinner(new SpinnerNumberModel(1, 1, metadata.frames(), 1));
                    final JPanel scope = new JPanel(new java.awt.GridLayout(0, 2, 6, 6));
                    scope.add(new JLabel("Registration channel")); scope.add(registrationChannel);
                    scope.add(new JLabel("Optical Z")); scope.add(z);
                    scope.add(new JLabel("Time point")); scope.add(t);
                    scope.add(new JLabel("Export defaults to all channels at this Z/T."));
                    if (JOptionPane.showConfirmDialog(this, scope, "Pin image scope for " + section.name(),
                            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
                    registrationChannel.commitEdit(); z.commitEdit(); t.commitEdit();
                    input = new RegistrationInput((Integer) registrationChannel.getValue(),
                            (Integer) z.getValue(), (Integer) t.getValue());
                    pinnedExportSelection = ExportSelection.allChannels(metadata,
                            input.slice(), input.frame());
                    initializePinnedDraft = !hasDraft;
                }
                input.validateAgainst(item.verifiedSource().metadata());
                if (pinnedExportSelection != null) {
                    pinnedExportSelection.validateAgainst(item.verifiedSource().metadata());
                    if (pinnedExportSelection.slice() != input.slice()
                            || pinnedExportSelection.frame() != input.frame()) {
                        throw new IllegalArgumentException(
                                "Export Z/T must match the registration scope");
                    }
                }
            }
        } catch (RuntimeException | java.text.ParseException invalid) {
            JOptionPane.showMessageDialog(this, invalid.getMessage(), "Check image scope", JOptionPane.ERROR_MESSAGE);
            return;
        }
        project.setStatus(section.id(), BatchReviewStatus.OPENING,
                "Preparing an independent source-preserving section crop");
        setOpening(true);
        status.setText("Preparing " + section.name() + "…");
        new SwingWorker<ImagePlus, Void>() {
            @Override
            protected ImagePlus doInBackground() throws Exception {
                final ImagePlus sectionImage = new SectionImageExtractor()
                        .extract(item);
                if (initializePinnedDraft) {
                    final Path legacyDraft = BatchManualRoiExporter.draftFile(project, section);
                    if (!Files.isRegularFile(legacyDraft)
                            && !Files.isRegularFile(ManualRoiSessionStore.scopedFile(legacyDraft))) {
                        final var cropSnapshot = new ImagePlusSourceImage(sectionImage).snapshot();
                        final ManualRoiSessionStore scopedDraft = new ManualRoiSessionStore(
                                legacyDraft, section.id(), section.width(), section.height(),
                                cropSnapshot.pixelSha256(), input,
                                () -> pinnedExportSelection);
                        scopedDraft.saveNow(new ReviewerRoiSession(section.id(),
                                section.width(), section.height()).snapshot());
                    }
                }
                final int currentIndex = project.indexOfSectionId(section.id());
                final int totalSections = project.items().size();
                final Runnable previous = currentIndex > 0
                        ? () -> navigateSection(section.id(), -1) : null;
                final Runnable next = currentIndex + 1 < totalSections
                        ? () -> navigateSection(section.id(), 1) : null;
                final List<String> targetAcronyms = item.reviewSettings()
                        .regionTargets().stream().map(BatchRegionTarget::acronym)
                        .toList();
                final var opening = BatchReviewNavigation.register(sectionImage,
                        () -> returnToSection(section.id()), project, section.id(),
                        previous, next, targetAcronyms, !manual && alignCrop && input != null);
                try {
                    new BatchSectionReviewLauncher().open(project, item, sectionImage,
                            settings.atlasCacheDirectory().toPath(), image -> commands.run(ReviewAlignmentCommand.class, true,
                        "sourceImage", sectionImage,
                        "simpleManualRegionMode", manual,
                        "registrationChannel", input.channel(),
                        "registrationSlice", input.slice(),
                        "registrationFrame", input.frame(),
                        "maximumPreviewDimension",
                        settings.maximumPreviewDimension(),
                        "initialCoronalLevel",
                        section.initialCoronalLevel(),
                        "useLocalDeepSlice",
                        settings.useLocalDeepSlice(),
                        "deepSliceRuntimeDirectory",
                        settings.deepSliceRuntimeDirectory(),
                        "deepSliceWorkDirectory",
                        settings.deepSliceWorkDirectory(),
                        "atlasCacheDirectory",
                        settings.atlasCacheDirectory(),
                        "reviewSectionId", section.id(),
                        "parentSourceName", section.sourceName(),
                        "parentSourcePixelSha256",
                        section.sourcePixelSha256(),
                        "parentSourceWidth", section.sourceWidth(),
                        "parentSourceHeight", section.sourceHeight(),
                        "sectionSourceOffsetX", section.minimumX(),
                        "sectionSourceOffsetY", section.minimumY(),
                        "manualRoiDraftPath", project.projectDirectory()
                                .resolve("sections").resolve(section.id())
                                .resolve("manual-rois.json").toString()).get());
                    opening.get();
                } catch (final Exception error) {
                    BatchReviewNavigation.unregister(sectionImage);
                    throw error;
                }
                return sectionImage;
            }

            @Override
            protected void done() {
                setOpening(false);
                try {
                    final ImagePlus sectionImage = get();
                    openSectionImages.put(section.id(), sectionImage);
                    project.setStatus(section.id(),
                            BatchReviewStatus.REVIEW_OPEN,
                            "Independent review window opened");
                    status.setText(section.name()
                            + " review is open; continue in that window");
                } catch (final InterruptedException error) {
                    Thread.currentThread().interrupt();
                    failed(section, "Opening was interrupted");
                } catch (final ExecutionException error) {
                    failed(section, rootMessage(error));
                }
            }
        }.execute();
    }

    private void returnToSection(final String sectionId) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> returnToSection(sectionId));
            return;
        }
        final var items = project.items();
        for (int index = 0; index < items.size(); index++) {
            if (items.get(index).section().id().equals(sectionId)) {
                project.select(index);
                break;
            }
        }
        final Window window = SwingUtilities.getWindowAncestor(this);
        if (window != null) {
            raiseWindow(window);
        }
    }

    private static void raiseWindow(final Window window) {
        if (window instanceof Frame frame) {
            frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
        }
        window.setVisible(true);
        window.toFront();
        window.requestFocus();
    }

    private void failed(
            final BatchSection section,
            final String message) {
        project.setStatus(section.id(), BatchReviewStatus.ERROR, message);
        status.setText("Could not open " + section.name());
        showError("Section review did not open", message);
    }

    private void exportSelectedManualRois() {
        final List<String> exportIds = checkedExportIdsInQueueOrder();
        if (exportIds.isEmpty()) {
            status.setText("Check one or more accepted sections to export their saved anatomical ROIs");
            return;
        }
        final JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(
                "Choose folder for checked section ROI exports");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        startBatchManualRoiExport(chooser.getSelectedFile().toPath(), exportIds);
    }

    void startBatchManualRoiExport(final Path folder,
            final List<String> selectedSectionIds) {
        final List<String> exportIds = List.copyOf(selectedSectionIds);
        if (closed || openingOrExporting || batchExportRunning
                || exportIds.isEmpty()) {
            return;
        }
        final Set<String> knownSectionIds = project.items().stream()
                .map(item -> item.section().id())
                .collect(java.util.stream.Collectors.toSet());
        if (!knownSectionIds.containsAll(exportIds)) {
            status.setText("The checked export selection changed; refresh and try again.");
            return;
        }
        final long generation = ++batchExportGeneration;
        final ExportCancellationToken cancellation =
                new ExportCancellationToken();
        batchExportCancellation = cancellation;
        batchExportTargetSectionIds = exportIds;
        batchExportRunning = true;
        setOpening(true);
        batchExport.setEnabled(false);
        status.setText("Publishing selected autosaved exact manual ROIs…");
        final SwingWorker<BatchManualRoiExporter.Result, String> worker =
                new SwingWorker<>() {
            @Override
            protected BatchManualRoiExporter.Result doInBackground() {
                return new BatchManualRoiExporter().export(folder, project,
                        exportIds, settings.registrationChannel(), cancellation,
                        (message, fraction) -> publish(message + " ("
                                + Math.round(fraction * 100) + "%)"));
            }

            @Override
            protected void process(final java.util.List<String> chunks) {
                if (!isCurrentBatchExport(generation, exportIds, this)) return;
                status.setText(cancellation.isCancellationRequested()
                        ? "Cancelling batch export before publication…"
                        : chunks.get(chunks.size() - 1));
                updateBatchExportCancelAction();
            }

            @Override
            protected void done() {
                BatchManualRoiExporter.Result result = null;
                Throwable failure = null;
                try {
                    result = get();
                } catch (final InterruptedException error) {
                    Thread.currentThread().interrupt();
                    failure = error;
                } catch (final ExecutionException error) {
                    failure = error.getCause() == null ? error : error.getCause();
                }
                final boolean current = isCurrentBatchExport(
                        generation, exportIds, this);
                if (batchExportWorker == this) {
                    batchExportWorker = null;
                    batchExportCancellation = null;
                    batchExportTargetSectionIds = List.of();
                    batchExportRunning = false;
                }
                if (current || (!closed && batchExportWorker == null
                        && generation <= batchExportGeneration)) {
                    setOpening(false);
                }
                if (!current) return;
                if (result != null) {
                    status.setText("Exported " + result.exportedRois()
                            + " anatomical ROI(s) from " + result.exportedSections()
                            + " checked section(s) to "
                            + result.publishedDirectory());
                    if (!java.awt.GraphicsEnvironment.isHeadless()) {
                        JOptionPane.showMessageDialog(WholeSlideBatchPanel.this,
                            "Checked section ROI export complete:\n"
                                    + result.publishedDirectory()
                                    + (result.skippedSections().isEmpty()
                                    ? "" : "\n\nSkipped:\n"
                                    + String.join("\n",
                                            result.skippedSections())),
                            "AtlasAlign checked export complete",
                            JOptionPane.INFORMATION_MESSAGE);
                    }
                } else if (failure instanceof ExportCancelledException) {
                    status.setText("Export cancelled before publication; no batch folder was published.");
                } else {
                    status.setText("Batch export failed; no new batch folder was published.");
                    if (!java.awt.GraphicsEnvironment.isHeadless()) {
                        showError("Batch export failed", rootMessage(failure == null
                                ? new IllegalStateException("Export did not return a result")
                                : failure));
                    }
                }
            }
        };
        batchExportWorker = worker;
        updateBatchExportCancelAction();
        worker.execute();
    }

    private boolean isCurrentBatchExport(final long generation,
            final List<String> sectionIds,
            final SwingWorker<BatchManualRoiExporter.Result, String> worker) {
        return !closed && generation == batchExportGeneration
                && batchExportWorker == worker
                && batchExportTargetSectionIds.equals(sectionIds);
    }

    private void requestBatchExportCancellation() {
        final ExportCancellationToken cancellation = batchExportCancellation;
        if (cancellation != null && cancellation.isCancellationRequested()) {
            status.setText("Cancelling batch export before publication…");
        } else if (cancellation != null && cancellation.requestCancellation()) {
            status.setText("Cancelling batch export before publication…");
        } else {
            status.setText("Batch export is publishing; cancellation is no longer available.");
        }
        updateBatchExportCancelAction();
    }

    private void updateBatchExportCancelAction() {
        final ExportCancellationToken cancellation = batchExportCancellation;
        final boolean visible = batchExportRunning && !closed;
        cancelBatchExport.setVisible(visible);
        cancelBatchExport.setEnabled(visible && cancellation != null
                && cancellation.canRequestCancellation());
        cancelBatchExport.setText(!visible ? "Cancel export"
                : cancellation != null && cancellation.isCancellationRequested()
                        ? "Cancelling…"
                        : cancellation != null && !cancellation.canRequestCancellation()
                                ? "Finishing export…" : "Cancel export");
    }

    private void setOpening(final boolean value) {
        openingOrExporting = value;
        open.setEnabled(!value);
        openNext.setEnabled(!value);
        complete.setEnabled(!value);
        batchExport.setEnabled(!value && !checkedExportIdsInQueueOrder().isEmpty());
        markStep.setEnabled(!value);
        reviewStep.setEnabled(!value);
        exportStep.setEnabled(!value && !checkedExportIdsInQueueOrder().isEmpty());
        replacementMarker.setEnabled(!value);
        savePreset.setEnabled(!value);
        updateSelectionTargetButtons();
        updateBatchExportCancelAction();
        if (value) {
            overview.setMarkingEnabled(false);
        }
        updateExportSelectionSummary();
        updateSuggestionControls();
    }

    private void projectChanged() {
        if (SwingUtilities.isEventDispatchThread()) {
            refresh();
        } else {
            SwingUtilities.invokeLater(this::refresh);
        }
    }

    private void refresh() {
        final Set<String> retainedSectionSelection = selectedQueueSectionIds();
        final Set<String> retainedProposalSelection = new LinkedHashSet<>();
        for (final SlideSectionProposal proposal
                : proposalQueue.getSelectedValuesList()) {
            retainedProposalSelection.add(proposal.id());
        }
        updating = true;
        try {
            final SlideSectionProposal selectedProposal = project.selectedProposal()
                    .orElse(null);
            if (selectedProposal != null && !proposalSelectionTouched) {
                retainedProposalSelection.add(selectedProposal.id());
            }
            final String selectedMarkerId = selectedProposal != null
                    ? selectedProposal.id()
                    : project.items().isEmpty() ? null
                            : project.selected().section().id();
            final boolean splitGeometryChanged = splitTargetId != null
                    && !splitSourceVertices.equals(markerVertices(splitTargetId));
            if (splitTargetId != null && (splitGeometryChanged
                    || !splitTargetId.equals(selectedMarkerId))) {
                clearSplitPreview();
                if (splitGeometryChanged) {
                    status.setText("Split preview cleared because the marker changed. Draw a new split line to preview the current bounds.");
                }
            }
            listModel.clear();
            project.items().forEach(listModel::addElement);
            proposalModel.clear();
            project.proposals().forEach(proposalModel::addElement);
            final boolean hasAcceptedSelection = selectedProposal == null
                    && !project.items().isEmpty();
            final int[] selectedIndices = java.util.stream.IntStream.range(0,
                    listModel.size()).filter(index -> retainedSectionSelection
                            .contains(listModel.get(index).section().id()))
                    .toArray();
            if (hasAcceptedSelection) {
                if (selectedIndices.length > 0) {
                    queue.setSelectedIndices(selectedIndices);
                } else {
                    queue.setSelectedIndex(project.selectedIndex());
                }
            } else {
                queue.clearSelection();
            }
            final int selectedProposalIndex = selectedProposal == null ? -1
                    : java.util.stream.IntStream.range(0, proposalModel.size())
                            .filter(index -> proposalModel.get(index).id()
                                    .equals(selectedProposal.id()))
                            .findFirst().orElse(-1);
            final int[] selectedProposalIndices = java.util.stream.IntStream
                    .range(0, proposalModel.size())
                    .filter(index -> retainedProposalSelection.contains(
                            proposalModel.get(index).id()))
                    .toArray();
            if (selectedProposalIndices.length > 0) {
                proposalQueue.setSelectedIndices(selectedProposalIndices);
                if (selectedProposalIndex >= 0) {
                    final var selectionModel = proposalQueue.getSelectionModel();
                    selectionModel.setAnchorSelectionIndex(selectedProposalIndex);
                    if (selectionModel instanceof DefaultListSelectionModel model) {
                        model.moveLeadSelectionIndex(selectedProposalIndex);
                    }
                    proposalQueue.ensureIndexIsVisible(selectedProposalIndex);
                }
            } else {
                proposalQueue.clearSelection();
            }
            final int count = project.items().size();
            acceptedListBorder.setTitle("Accepted sections (" + count
                    + ") — select review-preset targets");
            proposalListBorder.setTitle("Pending proposals ("
                    + project.proposals().size() + ") — accept explicitly");
            repaint();
            updateExportSelectionControls();
            final boolean changedSelection;
            if (selectedProposal != null) {
                changedSelection = !selectedProposal.id().equals(inspectedSectionId);
                inspectedSectionId = selectedProposal.id();
                if (changedSelection) coronalLevel.setValue(264);
                final BatchSourceContext context = project.source(
                        selectedProposal.sourceId()).orElse(null);
                sectionName.setText(selectedProposal.name());
                sectionName.setEnabled(false);
                coronalLevel.setEnabled(true);
                if (context == null) {
                    source.setText("Source: unavailable");
                    preview.clear();
                } else {
                    source.setText("Source: " + context.sourceName());
                    final int channel = project.suggestionRules(context.id()).channel();
                    preview.showProposal(context, selectedProposal, channel,
                            detectedSlidePreview != null && detectedSlidePreview.matches(context, channel)
                                    ? detectedSlidePreview.image() : null);
                }
                final BatchMarkerGeometry.Bounds proposalBounds =
                        BatchMarkerGeometry.bounds(selectedProposal.markerVertices());
                bounds.setText("Proposal bounds: x=" + proposalBounds.x()
                        + ", y=" + proposalBounds.y() + ", "
                        + proposalBounds.width() + "×" + proposalBounds.height());
                sectionProgress.setText(proposalDescription(selectedProposal));
                open.setText("Use this crop and align");
                open.setToolTipText("Open the selected crop using the slide's suggestion channel and current depth and time. Preview its atlas border.");
            } else if (hasAcceptedSelection) {
                final BatchReviewItem selectedItem = project.selected();
                final BatchSection selected = selectedItem.section();
                changedSelection = !selected.id().equals(inspectedSectionId);
                inspectedSectionId = selected.id();
                preview.showSection(selectedItem, settings.registrationChannel());
                sectionName.setText(selected.name());
                sectionName.setEnabled(true);
                coronalLevel.setValue(selected.initialCoronalLevel());
                final var progress = selectedItem.progress();
                coronalLevel.setEnabled(progress.checkpointPath() == null);
                source.setText("Source: " + selected.sourceName());
                bounds.setText("Source bounds: x=" + selected.minimumX()
                        + ", y=" + selected.minimumY() + ", "
                        + selected.width() + "×" + selected.height());
                sectionProgress.setText(progress.summary().replace(" · ", "\n")
                        + project.checkpoint(selectedItem).map(path -> "\nCheckpoint: " + path).orElse("")
                        + (selected.status() == BatchReviewStatus.ERROR ? "\n" + selected.statusDetail() : "")
                        + (selectedItem.reviewSettings().presetName() == null ? ""
                                : "\nPreset: " + selectedItem.reviewSettings().presetName())
                        + (selectedItem.reviewSettings().exceptionReason().isEmpty() ? ""
                                : "\nPreset exception: " + selectedItem.reviewSettings().exceptionReason())
                        + (selectedItem.reviewSettings().replacementOfSectionId() == null ? ""
                                : "\nReplacement of: " + sectionName(selectedItem
                                        .reviewSettings().replacementOfSectionId())));
                open.setToolTipText(null);
                open.setText(progress.checkpointPath() == null ? "Open selected review" : "Resume saved review");
            } else {
                changedSelection = !"".equals(inspectedSectionId);
                inspectedSectionId = "";
                final BatchSourceContext context = project.primarySource().orElse(null);
                sectionName.setText("");
                sectionName.setEnabled(false);
                coronalLevel.setValue(264);
                coronalLevel.setEnabled(!openingOrExporting);
                if (context == null) {
                    source.setText("No verified whole-slide source");
                    bounds.setText("");
                    sectionProgress.setText("Open a whole-slide source to create manual or automatic pending proposals.");
                    preview.clear();
                } else {
                    source.setText("Source: " + context.sourceName());
                    bounds.setText("Source bounds: full image, "
                            + context.verifiedSource().metadata().width() + "×"
                            + context.verifiedSource().metadata().height());
                    preview.showSection(WholeSlideOverviewPanel.sourcePreviewItem(
                            context), Math.min(settings.registrationChannel(),
                                    context.source().getNChannels()));
                    sectionProgress.setText("Select a detected marker to align that section. You can also draw a marker around the tissue.");
                }
                open.setToolTipText(null);
                open.setText("Select a section to align");
            }
            overview.showProject(project, settings.registrationChannel());
            final boolean reviewable = hasAcceptedSelection
                    && selectedProposal == null;
            open.setEnabled(!openingOrExporting && (singleProposalSelected()
                    || reviewable && project.selected().section().status() != BatchReviewStatus.OPENING));
            openNext.setEnabled(!openingOrExporting && count > 0);
            complete.setEnabled(!openingOrExporting && reviewable);
            markStep.setEnabled(!openingOrExporting);
            reviewStep.setEnabled(open.isEnabled());
            replacementMarker.setEnabled(!openingOrExporting && reviewable);
            saveSectionSettings.setEnabled(!openingOrExporting && reviewable);
            moveSectionUp.setEnabled(!openingOrExporting && reviewable
                    && project.selectedIndex() > 0);
            moveSectionDown.setEnabled(!openingOrExporting && reviewable
                    && project.selectedIndex() + 1 < count);
            savePreset.setEnabled(!openingOrExporting && reviewable);
            updateSelectionTargetButtons();
            commitSplit.setEnabled(!openingOrExporting
                    && splitTargetId != null && splitParts.size() == 2);
            undoMarkerEdit.setEnabled(!openingOrExporting && project.canUndo());
            redoMarkerEdit.setEnabled(!openingOrExporting && project.canRedo());
            updateSuggestionControls();
            final String selectedPreset = presetChooser.getSelectedItem() instanceof BatchReviewPreset value
                    ? value.name() : null;
            presetChooser.removeAllItems();
            for (final BatchReviewPreset preset : project.presets()) {
                presetChooser.addItem(preset);
                if (selectedPreset != null && preset.name().equalsIgnoreCase(selectedPreset)) {
                    presetChooser.setSelectedItem(preset);
                }
            }
            if (changedSelection) {
                SwingUtilities.invokeLater(() -> {
                    if (inspectorScroll != null) {
                        inspectorScroll.getViewport().setViewPosition(new java.awt.Point(0, 0));
                    }
                });
            }
        } finally {
            updating = false;
        }
    }

    private void updateSuggestionControls() {
        final BatchSourceContext context = selectedSourceContext();
        final boolean hasSource = context != null;
        final SlideSuggestionRules rules = hasSource
                ? project.suggestionRules(context.id())
                : project.suggestionRules();
        final boolean wasUpdating = updating;
        updating = true;
        try {
            suggestionChannel.removeAllItems();
            if (hasSource) {
                final int channels = Math.max(1, context.source().getNChannels());
                for (int channel = 1; channel <= channels; channel++) {
                    suggestionChannel.addItem(channel);
                }
                final int preferred = Math.min(rules.channel(), channels);
                suggestionChannel.setSelectedItem(preferred);
            }
            polarity.setSelectedItem(rules.polarity());
            minimumSourceArea.setValue(rules.minimumSourceArea());
        } finally {
            updating = wasUpdating;
        }
        final boolean idle = !openingOrExporting && suggestionWorker == null;
        suggestionChannel.setEnabled(hasSource && idle);
        polarity.setEnabled(hasSource && idle);
        minimumSourceArea.setEnabled(hasSource && idle);
        suggestSections.setEnabled(hasSource && idle);
        cancelSuggestions.setEnabled(suggestionWorker != null);
    }

    private void saveSuggestionRulesFromControls() {
        if (updating || suggestionWorker != null) return;
        final BatchSourceContext context = selectedSourceContext();
        if (context == null
                || !(suggestionChannel.getSelectedItem() instanceof Integer channel)
                || polarity.getSelectedItem() == null) return;
        try {
            project.setSuggestionRules(context.id(), new SlideSuggestionRules(channel,
                    (SlideSectionSuggester.Polarity) polarity.getSelectedItem(),
                    ((Number) minimumSourceArea.getValue()).longValue()));
        } catch (final RuntimeException invalid) {
            status.setText("Suggestion settings were not saved: "
                    + rootMessage(invalid));
        }
    }

    private static String proposalDescription(
            final SlideSectionProposal proposal) {
        final String kind = switch (proposal.origin()) {
            case AUTOMATIC -> "Automatic threshold/component bounding-box proposal";
            case MANUAL -> "Reviewer-drawn marker proposal";
            case SPLIT -> "Split marker proposal";
        };
        final String evidence = proposal.origin()
                == SlideSectionProposal.Origin.AUTOMATIC
                        ? "\nPreview: " + proposal.previewWidth() + "×"
                                + proposal.previewHeight() + "\nTissue threshold: "
                                + proposal.threshold() + "\nComponent pixels: "
                                + proposal.componentPixels()
                                + "\nApproximate source area: "
                                + Math.round(proposal.approximateSourceArea())
                                + " source px²"
                        : "";
        return kind + evidence
                + "\nPending only. Inspect marker bounds and accept explicitly to create a review section."
                + (proposal.replacementOfSectionId() == null ? ""
                        : "\nReplacement of: "
                                + proposal.replacementOfSectionId());
    }

    private void showError(final String title, final String message) {
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            status.setText(title + ": " + message);
            return;
        }
        JOptionPane.showMessageDialog(this, message, title,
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

    private static void addInspectorRow(final JPanel panel, final Component component) {
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = GridBagConstraints.RELATIVE;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.anchor = GridBagConstraints.NORTHWEST;
        constraints.insets = new Insets(2, 4, 2, 4);
        panel.add(component, constraints);
    }

    private static JPanel row(final Component... components) {
        final JPanel panel = new JPanel(new FlowLayout(
                FlowLayout.LEFT, 4, 2));
        for (final Component component : components) {
            panel.add(component);
        }
        return panel;
    }

    private static JTextArea text(final String value) {
        final JTextArea area = new JTextArea(value);
        area.setRows(2);
        area.setColumns(24);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setEditable(false);
        area.setOpaque(false);
        area.setFocusable(false);
        area.setBorder(BorderFactory.createEmptyBorder(4, 2, 6, 2));
        return area;
    }

    private final class InspectorPanel extends JPanel implements Scrollable {
        private InspectorPanel() {
            super(new GridBagLayout());
        }

        @Override
        public void doLayout() {
            super.doLayout();
            if (!(getParent() instanceof JViewport viewport) || viewport.getHeight() == 0) return;
            // Border titles, buttons and scroll bars have different metrics on each platform.
            // Size the first preview to the actual space below the two review buttons.
            final int height = Math.max(48, Math.min(136, viewport.getHeight() - preview.getY() - 2));
            if (preview.getPreferredSize().height != height) {
                preview.setPreferredSize(new Dimension(280, height));
                preview.setMinimumSize(new Dimension(100, height));
                super.doLayout();
            }
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(16, visible.height - 16);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static final class QueueRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                final JList<?> list,
                final Object value,
                final int index,
                final boolean selected,
                final boolean focus) {
            final BatchReviewItem item = (BatchReviewItem) value;
            final BatchSection section = item.section();
            final Component rendered = super.getListCellRendererComponent(list,
                    "S" + (index + 1) + "  " + section.name() + "  • "
                            + section.status().displayName() + "  • "
                            + (item.progress().saveState() == BatchSectionProgress.SaveState.SAVED ? "Saved"
                                    : item.progress().saveState() == BatchSectionProgress.SaveState.FAILED ? "Save failed"
                                    : "Unsaved")
                            + (item.progress().exportState() == BatchSectionProgress.ExportState.CURRENT ? " • ROI current"
                                    : item.progress().exportState() == BatchSectionProgress.ExportState.STALE ? " • ROI stale" : ""),
                    index, selected, focus);
            setToolTipText(item.progress().summary());
            return rendered;
        }
    }

    private static final class ProposalRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                final JList<?> list,
                final Object value,
                final int index,
                final boolean selected,
                final boolean focus) {
            final SlideSectionProposal proposal = (SlideSectionProposal) value;
            final String origin = switch (proposal.origin()) {
                case AUTOMATIC -> "automatic";
                case MANUAL -> "manual";
                case SPLIT -> "split";
            };
            final Component rendered = super.getListCellRendererComponent(list,
                    "P" + (index + 1) + ". " + proposal.name() + " • " + origin,
                    index, selected, focus);
            setToolTipText(proposal.origin()
                    == SlideSectionProposal.Origin.AUTOMATIC
                            ? "Pending automatic proposal; threshold "
                                    + proposal.threshold() + ", preview "
                                    + proposal.previewWidth() + "×"
                                    + proposal.previewHeight()
                            : "Pending " + origin + " proposal; accept explicitly");
            return rendered;
        }
    }

    private static final class PresetRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(
                final JList<?> list,
                final Object value,
                final int index,
                final boolean selected,
                final boolean focus) {
            final String label = value instanceof BatchReviewPreset preset
                    ? preset.name() : "Choose a saved review preset…";
            return super.getListCellRendererComponent(list, label, index,
                    selected, focus);
        }
    }
}
