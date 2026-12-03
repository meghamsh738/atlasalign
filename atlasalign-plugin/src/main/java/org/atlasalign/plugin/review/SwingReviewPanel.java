package org.atlasalign.plugin.review;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.event.ItemEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.prefs.Preferences;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JColorChooser;
import javax.swing.JComponent;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ListDataEvent;
import javax.swing.event.ListDataListener;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.plaf.basic.ComboPopup;
import org.atlasalign.application.AllenCoronalLevel;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.AtlasPlaneTilt;
import org.atlasalign.application.ConfidenceEvidence;
import org.atlasalign.application.AlignmentReviewBasis;
import org.atlasalign.application.InitialPlaneProposal;
import org.atlasalign.application.InitialPlaneSource;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.LandmarkPair;
import org.atlasalign.application.LandmarkRole;
import org.atlasalign.application.HalfAtlasCoverage;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.ReviewWorkflowMode;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.application.manual.BoundaryFitAnchor;
import org.atlasalign.application.manual.BoundaryFitMatch;
import org.atlasalign.application.manual.BoundaryFitModel;
import org.atlasalign.application.manual.BoundaryWarpSolver;
import org.atlasalign.application.manual.ManualWarpValidationPolicy;
import org.atlasalign.application.manual.ManualWarpSafetyReport;
import org.atlasalign.application.manual.ManualWarpControlOrigin;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;
import org.atlasalign.plugin.manual.GuidedManualWizardPanel;
import org.atlasalign.plugin.export.ManualRoiExportService;
import org.atlasalign.plugin.export.SourceSpaceExportService;

/**
 * Thin Swing implementation of the review boundary. Constructing this panel
 * never creates or displays a top-level window.
 */
public final class SwingReviewPanel extends JPanel
        implements ReviewView {

    /** Fits inside the minimum inspector after its border and scroll bar. */
    private static final int CONTROL_TEXT_WIDTH = 200;
    private static final int INSPECTOR_PREFERRED_WIDTH = 400;
    private static final int INSPECTOR_MINIMUM_WIDTH = 340;

    private final ReviewController controller;
    private final Optional<SourceSpaceExportService> exportService;
    private final Optional<ManualRoiExportService> manualRoiExportService;
    private final String sourceName;
    private final ReviewCanvas canvas;
    private final PreviewMapping manualRoiMapping;
    private final ReviewerRoiSession manualRoiSession;
    private final ManualRoiEditorPanel manualRoiEditor;
    private final ManualRegionPickerPanel manualRegionPicker;
    private final JPanel manualRegionContents = new ViewportWidthPanel();
    private final JPanel manualRegionToolbar = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 2));
    private final JPanel fixedFooter = new JPanel(new BorderLayout(0, 2));
    private final JPanel canvasFooter = new JPanel(new BorderLayout());
    private boolean manualRegionMode;
    private final javax.swing.Timer planeSliderTimer = new javax.swing.Timer(100,
            event -> flushPlaneSliders());
    private final JSlider levelSlider = new JSlider(
            SwingConstants.HORIZONTAL,
            0,
            AllenCoronalLevel.PLANE_COUNT - 1,
            AllenCoronalLevel.PLANE_COUNT / 2);
    private final JLabel levelLabel = new JLabel();
    private final JLabel tiltLabel = new JLabel("Left–right cutting tilt (°)");
    private final JLabel horizontalTiltLabel = new JLabel("Top–bottom cutting tilt (°)");
    private final JSlider sagittalTiltSlider = new JSlider(
            -45, 45, 0);
    private final JSlider horizontalTiltSlider = new JSlider(
            -45, 45, 0);
    private final JSpinner leftRightTiltValue = new JSpinner(new SpinnerNumberModel(0.0, -45.0, 45.0, 0.1));
    private final JSpinner topBottomTiltValue = new JSpinner(new SpinnerNumberModel(0.0, -45.0, 45.0, 0.1));
    private final CuttingPlaneDiagram cuttingPlaneDiagram = new CuttingPlaneDiagram();
    private final JToggleButton cuttingPlaneHelp = new JToggleButton("Check cutting plane");
    private final JButton returnToCci = new JButton("Return to CCI");
    private final JPanel analysisReturnRail = compactToolbarRow();
    private JPanel cuttingPlaneGuide;
    private Runnable cuttingPlaneReturn;
    private ReviewWorkflowStage beforePlaneCheck;
    private final JLabel initialProposal = new JLabel();
    private final JLabel automaticGuidance = new JLabel();
    private final JLabel previewContrast = new JLabel();
    private final JToggleButton automaticDetails = new JToggleButton(
            "Technical provenance…");
    private final JTextArea automaticProvenance = new JTextArea(8, 30);
    private final JCheckBox showAtlasAnatomy =
            new JCheckBox("Show atlas anatomy");
    private final JRadioButton orientationUnconfirmed =
            new JRadioButton("Provisional direct (unconfirmed)");
    private final JRadioButton orientationDirect =
            new JRadioButton("Direct: atlas left → image left");
    private final JRadioButton orientationReflected =
            new JRadioButton("Reflected: atlas left → image right");
    private final JRadioButton hemisphereLeft =
            new JRadioButton("Left");
    private final JRadioButton hemisphereRight =
            new JRadioButton("Right");
    private final JRadioButton hemisphereUnsure =
            new JRadioButton("Unsure");
    private final JLabel halfFitSideSuggestion = wrappedLabel("", 260);
    private final JButton undo = new JButton("Undo");
    private final JButton redo = new JButton("Redo");
    private final JButton reset = new JButton("Reset proposal");
    private final JButton refineManually = new JButton("Refine manually");
    private final JButton guidedManualWizard = new JButton(
            "Guided manual workflow");
    private final JButton accept = new JButton("Accept alignment");
    private final JButton revoke = new JButton("Revoke acceptance");
    private final JCheckBox warnings =
            new JCheckBox("I acknowledge the listed review cautions");
    private final JLabel acceptance = new JLabel();
    private final JTextArea confidence = new JTextArea(13, 30);
    private final JTextField landmarkId = new JTextField(7);
    private final JTextField atlasX = new JTextField(5);
    private final JTextField atlasY = new JTextField(5);
    private final JTextField previewX = new JTextField(5);
    private final JTextField previewY = new JTextField(5);
    private final JRadioButton landmarkFitRole =
            new JRadioButton("FIT — influences transform", true);
    private final JRadioButton landmarkCheckRole =
            new JRadioButton("CHECK — independent residual");
    private final JToggleButton advancedPointEditing = new JToggleButton(
            "Advanced point editing…");
    private final JButton fitLandmarks = new JButton(
            "Fit similarity (2+)");
    private final JButton fitLandmarksAffine = new JButton(
            "Fit global affine (3+)");
    private final JButton fitLandmarksLocalWarp = new JButton(
            "Fit local warp (4+)");
    private final JButton clearLocalWarp = new JButton(
            "Clear internal warp");
    private final JButton fitLandmarksToolbar = new JButton(
            "Fit similarity");
    private final JButton fitLocalWarpToolbar = new JButton(
            "Fit local");
    private final JToggleButton transformTool = new JToggleButton(
            "Transform", true);
    private final JToggleButton borderTool = new JToggleButton("Border");
    private final JToggleButton pointsTool = new JToggleButton("Points");
    private final JToggleButton panTool = new JToggleButton("Pan");
    private final JLabel landmarkCaptureStatus = new JLabel(wrappedHtml(
            "Click Atlas first, then matching Tissue point."));
    private final JLabel localWarpStatus = new JLabel(wrappedHtml(
            "Local warp inactive. Global alignment remains authoritative."));
    private final JLabel outlineWarpStatus = new JLabel(wrappedHtml(
            "Manual outline warp inactive."));
    private final JRadioButton targetNone =
            new JRadioButton("No target — all atlas structures", true);
    private final JRadioButton targetDg =
            new JRadioButton("DG — whole dentate gyrus");
    private final JRadioButton targetDgSg =
            new JRadioButton("DG-sg — granule cell layer");
    private final JRadioButton targetHpf =
            new JRadioButton("HPF — hippocampal formation");
    private final JRadioButton targetVs =
            new JRadioButton("VS — ventricular system");
    private final JRadioButton targetCc =
            new JRadioButton("cc — corpus callosum");
    private final JLabel targetRegionStatus = new JLabel(wrappedHtml(
            "No target selected; atlas points are unconstrained."));
    private final JButton seedAtlasLeftHandles = new JButton(
            "Set N on structure");
    private final JButton clearSelectedStructure = new JButton(
            "Clear selected structure");
    private final JSpinner hemisphereHandleCount = new JSpinner(
            new SpinnerNumberModel(6, 4, 12, 1));
    private final JCheckBox advancedHemisphereDensity = new JCheckBox(
            "Advanced density (13–24)");
    private final JRadioButton activeAtlasLeft = new JRadioButton(
            "Active atlas left", true);
    private final JRadioButton activeAtlasRight = new JRadioButton(
            "Active atlas right");
    private final JButton applyInteriorStage = new JButton("Continue to ROIs");
    private final JButton addInteriorPoint = new JButton(
            "Add dot");
    private final JButton cancelInteriorCalculation = new JButton(
            "Cancel calculation");
    private final JButton skipInteriorStage = new JButton(
            "Skip Interior — keep current warp");
    private final JButton pinInteriorPoint = new JButton("Pin selected point");
    private final JButton releaseInteriorPoint = new JButton("Release selected point");
    private final JToggleButton advancedInteriorDisclosure =
            new JToggleButton("Advanced…");
    private final JComboBox<Integer> interiorDotDensity =
            new JComboBox<>(new Integer[]{4, 6, 8, 12, 16, 24, 32, 48, 64});
    private final JLabel interiorDotStatus = new JLabel();
    private final JLabel interiorActionStatus = new JLabel(" ");
    private final JButton updateInteriorDots = new JButton(
            "Update dots both sides");
    private final JComboBox<Integer> structureControlDensity =
            new JComboBox<>(new Integer[]{4, 6, 8, 12, 16, 24, 32, 48, 64});
    private final JSlider structureRoiSize = new JSlider(75, 300, 100);
    private final JLabel structureRoiSizeValue = new JLabel("100%");
    private final JSlider structureBladeGap = new JSlider(-50, 100, 0);
    private final JLabel structureBladeGapValue = new JLabel("0%");
    private final JButton calculateStructureChanges = new JButton(
            "Calculate structure preview");
    private final JButton applyStructureChanges = new JButton(
            "Apply structure changes");
    private final JButton useValidStructurePreview = new JButton(
            "Use valid preview as draft");
    private final JButton resetHighlightedStructureUnit = new JButton(
            "Reset highlighted pair/dot");
    private final JButton cancelStructureChanges = new JButton(
            "Cancel changes");
    private final JButton skipStructureStage = new JButton(
            "Skip Structure — keep current warp");
    private final JCheckBox previewExportedRoi = new JCheckBox(
            "Preview exported ROI");
    private final JLabel structureAdjustmentStatus = new JLabel(
            "Set points to begin a Structure draft");
    private final JComboBox<Integer> boundaryControlDensity =
            new JComboBox<>(new Integer[]{4, 6, 8, 12, 16, 24, 36, 48});
    private final JComboBox<ReviewSectionMode> sectionMode =
            new JComboBox<>(ReviewSectionMode.values());
    private final JButton resuggestBoundary = new JButton(
            "Suggest outline");
    private final JButton drawTissueCrop = new JButton(
            "Draw section outline");
    private final JButton finishTissueCrop = new JButton(
            "Finish outline");
    private final JButton cancelTissueCropDraw = new JButton(
            "Cancel drawing");
    private final JLabel tissueCropDrawStatus = new JLabel("Outline guides alignment; ROIs define exports.");
    private final JButton editSectionOutline = new JButton("Edit outline");
    private final JButton undoSectionOutline = new JButton("Undo stroke");
    private final JComboBox<String> sectionOutlineMode = new JComboBox<>(new String[]{"Polygon", "Freehand"});
    private final java.util.EnumMap<ReviewWorkflowStage, java.util.Set<String>> stageDotSelections =
            new java.util.EnumMap<>(ReviewWorkflowStage.class);
    private final java.util.EnumMap<ReviewWorkflowStage, Boolean> stageSelectionModes =
            new java.util.EnumMap<>(ReviewWorkflowStage.class);
    private final JButton suggestBoundaryFit = new JButton(
            "Start matching");
    private final JButton restartBoundaryFit = new JButton(
            "Restart points");
    private final JButton skipBoundaryFitStage = new JButton(
            "Skip Match — keep current placement");
    private final JCheckBox boundaryFitSeparateAxes = new JCheckBox(
            "Separate width/height");
    private final JButton applyBoundaryFit = new JButton("Apply");
    private final JButton cancelBoundaryFit = new JButton("Cancel");
    private final JButton includeBoundaryFitMatch = new JButton(
            "Skip selected");
    private final JButton removeBoundaryFitMatch = new JButton(
            "Clear selected endpoint");
    private final JLabel boundaryFitStatus = new JLabel(
            "Ready for guided matching");
    private final JButton suggestBoundaryWarpPairs = new JButton(
            "Edit border points");
    private final JButton resuggestBoundaryWarpPairs = new JButton(
            "Snap & apply now");
    private final JButton resetBoundaryWarpRequestedMoves = new JButton(
            "Reset pending point moves");
    private final JButton skipBoundaryWarpStage = new JButton(
            "Skip changes & continue");
    private final JButton calculateBoundaryWarp = new JButton(
            "Preview warp");
    private final JButton applyBoundaryWarp = new JButton("Apply warp");
    private final JButton cancelBoundaryWarp = new JButton("Discard border draft");
    private final JButton stopBoundaryWarp = new JButton("Stop calculation");
    private final JButton includeBoundaryWarpMatch = new JButton(
            "Ignore damaged edge");
    private final JButton restoreBoundaryWarpMatches = new JButton("Include selected points");
    private final JButton previousBorderDraft = new JButton("Previous border draft…");
    private final JLabel boundarySelectionCount = wrappedLabel("No points selected");
    private final JButton removeBoundaryWarpMatch = new JButton(
            "Remove selected points");
    private final JCheckBox includeOppositeHalfRemnant = new JCheckBox(
            "Include opposite-side remnant");
    private final JLabel boundaryWarpStatus = new JLabel(
            "Shift-click atlas border, then tissue border");
    private final JLabel boundaryWarpLeftStatus = new JLabel("Atlas left: no Border edits");
    private final JLabel boundaryWarpRightStatus = new JLabel("Atlas right: no Border edits");
    private final JTextField setupOtherGuideQuery = new JTextField(8);
    private final JButton selectSetupOtherGuide = new JButton("Find");
    private final JTextField otherGuideAcronym = new JTextField(8);
    private final JButton selectOtherGuide = new JButton("Find");
    private final JComboBox<String> setupGuideSearch = new JComboBox<>(
            new String[]{"All structures", "DG — Dentate gyrus",
                    "DG-sg — Dentate gyrus, granule cell layer",
                    "HPF — Hippocampal formation",
                    "VS — ventricular systems", "cc — corpus callosum"});
    private final JComboBox<String> guideSearch = new JComboBox<>(
            new String[]{"All structures", "DG — Dentate gyrus",
                    "DG-sg — Dentate gyrus, granule cell layer",
                    "HPF — Hippocampal formation",
                    "VS — ventricular systems", "cc — corpus callosum"});
    private final JRadioButton showBefore = new JRadioButton("Before");
    private final JRadioButton showAfter = new JRadioButton("After", true);
    private final JRadioButton showCompare = new JRadioButton("Compare");
    private final JButton toolbarUndo = new JButton("Atlas Undo");
    private final JButton toolbarRedo = new JButton("Atlas Redo");
    private final JButton toolbarReset = new JButton("Atlas Reset");
    private final JButton makeAtlasUpright = new JButton("Make upright");
    private final JButton autoFitSection = new JButton("Auto-fit to section");
    private final JButton cancelSetupFit = new JButton("Cancel fit");
    private final JLabel setupFitStatus = wrappedLabel("");
    private final JLabel setupPlaneOrigin = wrappedLabel("");
    private final JButton toolbarClearWarp = new JButton("Clear warp");
    private final JButton allSections = new JButton("All sections");
    private Runnable returnToSectionsAction;
    private final JPanel sectionNavigation = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
    private final JPanel batchRegionTargets = new JPanel(new BorderLayout(4, 2));
    private AtlasGuideBrowser setupAtlasBrowser;
    private AtlasGuideBrowser roiAtlasBrowser;
    private org.atlasalign.atlas.AtlasCoronalPlane browserPresencePlane;
    private long browserPresenceGeneration;
    private boolean synchronizingBrowserPreferences;
    private final JPanel alignStepRail = compactToolbarRow();
    private final JButton alignWorkflowButton = new JButton("Align");
    private final JButton toolbarBack = new JButton("Back");
    private final JButton toolbarNext = new JButton("Next");
    private final JButton toolbarSkip = new JButton("Skip step");
    private final JButton toolbarAccept = new JButton("Atlas Accept");
    private final JCheckBox showPointLabels = new JCheckBox("Point labels");
    private final JCheckBox outerBoundaries = new JCheckBox("Outer atlas boundary only", false);
    private final JCheckBox showAtlasBoundaries = new JCheckBox("Show atlas boundaries", true);
    private final JCheckBox lockAspectRatio = new JCheckBox("Lock proportions", true);
    private final JPanel precisionControls = new JPanel() {
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
    };
    private final JButton stagePrimary = new JButton("Continue");
    private final JLabel reviewStates = new JLabel();
    private final JLabel overlayLegend = new JLabel();
    private ReviewController.CompletedExport lastExport;
    private JPanel landmarkControls;
    private JPanel advancedInteriorControls;
    private JButton landmarksMode;
    private JButton localMode;
    private final JCheckBox showDeformationGrid = new JCheckBox("Warp grid");
    private final JCheckBox showDisplacementLines = new JCheckBox(
            "Displacement lines", true);
    private final JCheckBox tissueClipping = new JCheckBox("Limit atlas regions to section outline");
    private final JCheckBoxMenuItem editTissueCrop =
            new JCheckBoxMenuItem("Edit tissue crop");
    private final JButton viewOptions = new JButton("View ▾");
    private final JButton workflowGuide = new JButton("How to use");
    private final JPopupMenu viewPopup = new JPopupMenu();
    private final JMenuItem advancedMatch = new JMenuItem(
            "Advanced: numbered Match anchors…");
    private final JButton selectedGuideColor = new JButton("Selected color…");
    private final JButton dimGuideColor = new JButton("Dim color…");
    private final JSpinner guideThickness = new JSpinner(
            new SpinnerNumberModel(1.25, 0.5, 5.0, 0.25));
    private final JSlider overlayOpacity = new JSlider(0, 100, 65);
    private final JToggleButton pointListDetails = new JToggleButton(
            "Show point list…");
    private final JTextArea landmarkTable = new JTextArea(6, 30);
    private final JLabel errorStatus = new JLabel(" ");
    private final JLabel compactStatus = new JLabel("Ready");
    private JPanel manualPanel;
    private JPanel landmarkPanel;
    private JPanel canvasToolbar;
    private final javax.swing.JToggleButton selectDotsTool = new javax.swing.JToggleButton("Select dots");
    private final javax.swing.JToggleButton inspectRegionsTool = new javax.swing.JToggleButton("Identify atlas regions");
    private final JButton clearGuide = new JButton("Clear guide");
    private final javax.swing.JProgressBar calculationBar = new javax.swing.JProgressBar(0, 100);
    private final JLabel calculationDetail = new JLabel(" ");
    private final JPanel calculationRow = new JPanel(new BorderLayout(8, 0));
    private final JButton cancelCalculation = new JButton("Cancel calculation");
    private final WorkflowNoticePanel workflowNotice = new WorkflowNoticePanel();
    private String lastFailureTitle;
    private String lastFailureMessage;
    private long lastFailureRevision = -1;
    private long lastFailureGeneration = -1;
    private String lastBoundaryFailureMarkerIdentity = "";
    private final javax.swing.Timer calculationTimer = new javax.swing.Timer(150, event -> refreshCalculationProgress());
    private JPanel interactionToolbar;
    private JPanel boundaryFitPanel;
    private JPanel boundaryWarpPanel;
    private final CardLayout stageInspectorCards = new CardLayout();
    private final JPanel stageInspector = new JPanel(stageInspectorCards);
    private final JButton[] workflowStepButtons = java.util.Arrays.stream(
            ReviewWorkflowStage.values())
            .map(stage -> new JButton(stage.label()))
            .toArray(JButton[]::new);
    private ReviewWorkflowStage workflowStage =
            ReviewWorkflowStage.SETUP_AND_PLANE;
    private JPanel advancedPointForm;
    private JScrollPane landmarkTableScroll;
    private JScrollPane automaticProvenanceScroll;
    private ReviewViewModel latestModel;
    private boolean displayGeometryBlocked;
    private final java.util.Map<JComponent, Boolean> displayEnabledStates = new java.util.IdentityHashMap<>();
    private final CardLayout workflowCards = new CardLayout();
    private final JPanel workflowSurface = new JPanel(workflowCards);
    private final CardLayout inspectorCards = new CardLayout();
    private final JPanel inspectorSurface = new JPanel(inspectorCards);
    private GuidedManualWizardPanel guidedManualPanel;
    private SourceSpaceExportPanel exportPanel;
    private boolean exportInspectorVisible;
    private long pendingManualWarpMoveRevision = -1;
    private String selectedBoundaryFitMatchId;
    private final java.util.Set<String> selectedBoundaryWarpMatchIds = new java.util.LinkedHashSet<>();
    private boolean newSectionBorderPending;
    private boolean newSectionNeedsShapeReview;
    private ReviewSectionMode lastRenderedSectionMode;
    private ReviewSectionMode retainedSectionModePopupSelection;
    private boolean sectionModePopupEscapePressed;
    private final Preferences preferences = Preferences.userNodeForPackage(
            SwingReviewPanel.class).node("review-display");

    private boolean updating;
    private Runnable closeHandler = () -> {
    };

    public SwingReviewPanel(final ReviewController controller) {
        this(controller, Optional.empty(), Optional.empty(),
                defaultManualRoiSession(controller), "source-image");
    }

    public SwingReviewPanel(
            final ReviewController controller,
            final SourceSpaceExportService exportService,
            final String sourceName) {
        this(controller, Optional.of(Objects.requireNonNull(
                exportService, "exportService")), Optional.empty(),
                defaultManualRoiSession(controller), sourceName);
    }

    public SwingReviewPanel(
            final ReviewController controller,
            final SourceSpaceExportService exportService,
            final ManualRoiExportService manualRoiExportService,
            final ReviewerRoiSession manualRoiSession,
            final String sourceName) {
        this(controller, Optional.of(Objects.requireNonNull(
                        exportService, "exportService")),
                Optional.of(Objects.requireNonNull(
                        manualRoiExportService, "manualRoiExportService")),
                Objects.requireNonNull(manualRoiSession,
                        "manualRoiSession"), sourceName);
    }

    private SwingReviewPanel(
            final ReviewController controller,
            final Optional<SourceSpaceExportService> exportService,
            final Optional<ManualRoiExportService> manualRoiExportService,
            final ReviewerRoiSession manualRoiSession,
            final String sourceName) {
        super(new BorderLayout(8, 8));
        this.controller = Objects.requireNonNull(
                controller, "controller");
        this.exportService = Objects.requireNonNull(
                exportService, "exportService");
        this.manualRoiExportService = Objects.requireNonNull(
                manualRoiExportService, "manualRoiExportService");
        this.sourceName = Objects.requireNonNull(sourceName, "sourceName");
        this.manualRoiMapping = controller.state().basis().previewMapping();
        this.manualRoiSession = Objects.requireNonNull(
                manualRoiSession, "manualRoiSession");
        canvas = new ReviewCanvas(controller);
        canvas.setLandmarkCaptureListener(this::addClickedLandmark);
        canvas.setInteractionListener(new ReviewCanvas.InteractionListener() {
            @Override public void moveManualWarpControls(java.util.Map<String, Point2D> targets) {
                runCanvasEdit("Interior dots not moved", () -> controller.moveManualWarpControls(targets));
            }
            @Override public void moveBoundaryWarpTargets(java.util.Map<String, Point2D> targets) {
                runCanvasEdit("Border dots not moved", () -> controller.moveBoundaryWarpTargets(targets));
            }

            @Override
            public void translate(final double dx, final double dy) {
                if (disjoinedMode()) {
                    runCanvasEdit("Atlas half not moved", () ->
                            controller.translateManualSide(
                                    activeWarpSide(), dx, dy));
                } else {
                    controller.translate(dx, dy);
                }
            }

            @Override
            public void scaleUniform(
                    final double factor,
                    final Point2D pivot) {
                if (disjoinedMode()) {
                    runCanvasEdit("Atlas half not scaled", () ->
                            controller.scaleManualSide(activeWarpSide(),
                                    factor, pivot));
                } else {
                    controller.scaleUniform(factor, pivot);
                }
            }

            @Override
            public void scaleAxes(
                    final double scaleX,
                    final double scaleY,
                    final double axisRadians,
                    final Point2D pivot) {
                if (disjoinedMode()) {
                    runCanvasEdit("Atlas half not resized", () ->
                            controller.scaleManualSideAxes(activeWarpSide(),
                                    scaleX, scaleY, axisRadians, pivot));
                } else {
                    runCanvasEdit("Atlas not resized", () ->
                            controller.scaleAxes(scaleX, scaleY,
                                    axisRadians, pivot));
                }
            }

            @Override
            public void rotateRadians(
                    final double radians,
                    final Point2D pivot) {
                if (disjoinedMode()) {
                    runCanvasEdit("Atlas half not rotated", () ->
                            controller.rotateManualSide(activeWarpSide(),
                                    radians, pivot));
                } else {
                    controller.rotateRadians(radians, pivot);
                }
            }

            @Override
            public boolean canPreviewTranslate(
                    final double dx,
                    final double dy) {
                return disjoinedMode()
                        ? controller.canPreviewTranslateManualSide(
                                activeWarpSide(), dx, dy)
                        : controller.canPreviewTranslate(dx, dy);
            }

            @Override
            public boolean canPreviewScale(
                    final double factor,
                    final Point2D pivot) {
                return disjoinedMode()
                        ? controller.canPreviewScaleManualSide(
                                activeWarpSide(), factor, pivot)
                        : controller.canPreviewScale(factor, pivot);
            }

            @Override
            public boolean canPreviewScaleAxes(
                    final double scaleX,
                    final double scaleY,
                    final double axisRadians,
                    final Point2D pivot) {
                return disjoinedMode()
                        ? controller.canPreviewScaleManualSideAxes(
                                activeWarpSide(), scaleX, scaleY,
                                axisRadians, pivot)
                        : controller.canPreviewScaleAxes(
                                scaleX, scaleY, axisRadians, pivot);
            }

            @Override
            public boolean canPreviewRotate(
                    final double radians,
                    final Point2D pivot) {
                return disjoinedMode()
                        ? controller.canPreviewRotateManualSide(
                                activeWarpSide(), radians, pivot)
                        : controller.canPreviewRotate(radians, pivot);
            }

            @Override
            public void moveLandmarkAtlasPoint(
                    final String id,
                    final Point2D point) {
                controller.moveLandmarkAtlasPoint(id, point);
            }

            @Override
            public void moveLandmarkPreviewPoint(
                    final String id,
                    final Point2D point) {
                moveTissueEndpoint(id, point);
            }

            @Override
            public void moveManualWarpControlAndRefit(
                    final String id,
                    final Point2D point) {
                try {
                    pendingManualWarpMoveRevision = controller.state()
                            .contentRevision();
                    controller.moveManualWarpControlAndRefit(id, point);
                    if (latestModel.reviewState().contentRevision()
                            == pendingManualWarpMoveRevision) {
                        setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                                "Moved the selected tissue endpoint. The full "
                                + "local warp safety check is running off the "
                                + "display thread; an unsafe request stays at its "
                                + "last safe geometry."));
                    }
                } catch (final RuntimeException error) {
                    pendingManualWarpMoveRevision = -1;
                    showError("Manual warp control not updated",
                            messageOf(error));
                }
            }

            @Override
            public void transformStructureControls(
                    final java.util.List<String> controlIds,
                    final java.util.List<Point2D> requestedTargets) {
                try {
                    pendingManualWarpMoveRevision = controller.state()
                            .contentRevision();
                    controller.transformSelectedStructureControls(
                            activeWarpSide(), controlIds, requestedTargets);
                    setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                            "Requested shape updated. Keep moving cyan dots "
                            + "or adjusting the sliders, then press Calculate "
                            + "structure preview. No warp solve or review "
                            + "revision has run yet."));
                } catch (final RuntimeException error) {
                    pendingManualWarpMoveRevision = -1;
                    showError("Structure draft not updated",
                            messageOf(error));
                }
            }

            @Override
            public void manualWarpSideActivated(
                    final ManualHemisphereWarp2D.AtlasSide side) {
                setActiveAtlasSideSelection(side);
                updateHandleButtonLabels();
            }

            @Override
            public void manualWarpPointSelected(final Point2D point) {
                addInteriorPoint.setText("Add dot");
                addManualWarpPoint(point);
            }

            @Override
            public void manualWarpPointPlacementCancelled() {
                addInteriorPoint.setText("Add dot");
                if (workflowStage == ReviewWorkflowStage.INTERIOR) {
                    setInteriorActionStatus(
                            "Add canceled. No control was created.");
                }
            }

            @Override
            public void moveTissueSupportControl(
                    final String id,
                    final Point2D point) {
                runCanvasEdit("Tissue crop not changed", () ->
                        controller.moveTissueSupportControl(id, point));
            }

            @Override
            public void insertTissueSupportControl(
                    final int componentIndex,
                    final int afterVertexIndex,
                    final Point2D point) {
                runCanvasEdit("Tissue crop point not added", () ->
                        controller.insertTissueSupportControl(
                                componentIndex, afterVertexIndex, point));
            }

            @Override
            public void deleteTissueSupportControl(final String id) {
                runCanvasEdit("Tissue crop point not removed", () ->
                        controller.deleteTissueSupportControl(id));
            }

            @Override
            public void regionSelected(final int id) {
                controller.restoreSelectedRegion(java.util.Optional.of(id));
            }

            @Override
            public void tissueSupportTraceChanged(final int pointCount) {
                controller.cancelTissueSupportCalculation();
                updateTissueCropDrawControls(pointCount);
            }

            @Override
            public void landmarkSelected(final String id) {
                selectLandmark(id);
            }

            @Override
            public void moveBoundaryFitMatch(
                    final String id,
                    final ReviewController.BoundaryFitEndpoint endpoint,
                    final Point2D point) {
                runCanvasEdit("Boundary match not moved", () ->
                        controller.moveBoundaryFitMatch(
                                id, endpoint, point));
            }

            @Override
            public void setBoundaryFitTissuePoint(
                    final String id,
                    final Point2D tissuePoint) {
                runCanvasEdit("Boundary point not matched", () ->
                        controller.setBoundaryFitTissuePoint(
                                id, tissuePoint));
            }

            @Override
            public void clearBoundaryFitAnchor(final String id) {
                runCanvasEdit("Boundary match not cleared", () ->
                        controller.clearBoundaryFitAnchor(id));
            }

            @Override
            public void boundaryFitMatchSelected(final String id) {
                selectedBoundaryFitMatchId = id;
                runCanvasEdit("Boundary point not selected", () ->
                        controller.selectBoundaryFitAnchor(id));
                updateBoundaryFitSelectionButtons();
            }

            @Override
            public void cancelBoundaryFitForManualTransform() {
                selectedBoundaryFitMatchId = null;
                controller.cancelBoundaryFit();
            }

            @Override
            public void moveBoundaryWarpMatch(
                    final String id,
                    final ReviewController.BoundaryFitEndpoint endpoint,
                    final Point2D point) {
                runCanvasEdit("Border pair not moved", () ->
                        controller.moveBoundaryWarpMatch(
                                id, endpoint, point));
            }

            @Override
            public void addBoundaryWarpMatch(
                    final Point2D atlasPoint,
                    final Point2D tissuePoint) {
                runCanvasEdit("Border pair not added", () ->
                        controller.addBoundaryWarpMatch(
                                atlasPoint, tissuePoint));
            }

            @Override
            public void completeBoundaryWarpMatch(
                    final String id,
                    final Point2D tissuePoint) {
                runCanvasEdit("Border pair not completed", () ->
                        controller.completeBoundaryWarpMatch(
                                id, tissuePoint));
            }

            @Override
            public void removeBoundaryWarpMatch(final String id) {
                runCanvasEdit("Border pair not removed", () ->
                        controller.removeBoundaryWarpMatch(id));
            }

            @Override
            public void boundaryWarpMatchSelected(final String id) {
                boundaryWarpMatchesSelected(id == null ? java.util.Set.of() : java.util.Set.of(id));
            }

            @Override
            public void manualWarpControlSelected(final String id) {
                updateInteriorPinButtons();
            }

            @Override
            public void boundaryWarpMatchesSelected(final java.util.Set<String> ids) {
                selectedBoundaryWarpMatchIds.clear(); selectedBoundaryWarpMatchIds.addAll(ids);
                updateBoundaryWarpSelectionButtons();
            }

            @Override
            public void boundaryWarpSideActivated(
                    final ManualHemisphereWarp2D.AtlasSide side) {
                runCanvasEdit("Border side not activated", () ->
                        controller.activateBoundaryWarpSide(side));
                final boolean previous = updating;
                updating = true;
                try {
                    setActiveAtlasSideSelection(side);
                    canvas.setActiveHemisphereSide(side);
                } finally {
                    updating = previous;
                }
            }
        });
        group(
                orientationUnconfirmed,
                orientationDirect,
                orientationReflected);
        group(
                hemisphereLeft,
                hemisphereRight,
                hemisphereUnsure);
        group(transformTool, borderTool, pointsTool);
        group(landmarkFitRole, landmarkCheckRole);
        group(activeAtlasLeft, activeAtlasRight);
        group(targetNone, targetDg, targetDgSg, targetHpf, targetVs,
                targetCc);
        group(showBefore, showAfter, showCompare);
        showAtlasAnatomy.setToolTipText(
                "Show grayscale atlas anatomy (slower first load)");
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        canvas.setSingleTissuePane(true);
        transformTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
        /*
         * Keep the verified guide selectors non-editable.  Native macOS
         * Swing can leave an editable combo's text editor showing the old
         * value after its popup model has selected a new structure.  That
         * split state is particularly harmful here because the visible
         * label and the structure-refinement target then disagree.  The
         * verified choices are deliberately bounded, so a plain selector is
         * both clearer and deterministic across Fiji look-and-feel variants.
         */
        setupGuideSearch.setEditable(false);
        setupGuideSearch.setName("setupAnatomyGuideSearch");
        setupGuideSearch.setToolTipText(
                "Highlight a verified atlas structure while choosing the AP level and tilt");
        setupOtherGuideQuery.setName("setupOtherGuideQuery");
        selectSetupOtherGuide.setName("setupOtherGuideFind");
        setupOtherGuideQuery.setToolTipText(
                "Search the verified atlas ontology by acronym or structure name");
        guideSearch.setEditable(false);
        guideSearch.setName("ontologyGuideSearch");
        otherGuideAcronym.setName("structureOtherGuideQuery");
        selectOtherGuide.setName("structureOtherGuideFind");
        otherGuideAcronym.setToolTipText(
                "Search the verified atlas ontology by acronym or structure name");
        loadDisplayPreferences();
        manualRoiEditor = new ManualRoiEditorPanel(
                this.manualRoiSession, manualRoiMapping, canvas,
                this.manualRoiExportService, this.sourceName,
                this::defaultManualRoiSide);
        manualRoiEditor.setImageScopeController(controller);
        controller.bindManualExportOptions(manualRoiEditor::includeCombinedUnion);
        manualRoiEditor.addPropertyChangeListener("exportOptions", event -> { updateReviewStates(); controller.exportOptionsChanged(); });
        manualRoiEditor.addPropertyChangeListener("exportRunning", event -> updateStagePrimary());
        this.manualRoiSession.addListener(() -> SwingUtilities.invokeLater(
                () -> { refreshManualRoiSummary(); updateReviewStates(); updateStagePrimary(); updateContextUndo(); }));
        controller.addExportListener(event -> SwingUtilities.invokeLater(() -> {
            lastExport = event; updateReviewStates();
        }));
        controller.addProjectChangeListener(() -> SwingUtilities.invokeLater(this::updateReviewStates));
        final JComponent controls = buildControls();
        controls.setPreferredSize(new Dimension(
                INSPECTOR_PREFERRED_WIDTH, 650));
        controls.setMinimumSize(new Dimension(
                INSPECTOR_MINIMUM_WIDTH, 420));
        inspectorSurface.setName("reviewInspectorCards");
        inspectorSurface.add(controls, "alignment");
        manualRegionPicker = new ManualRegionPickerPanel(controller, () -> {
            if (manualRegionMode && latestModel != null) {
                manualRoiEditor.updateModel(latestModel);
                controller.exportOptionsChanged();
            }
        });
        manualRegionContents.setLayout(new BorderLayout(0, 4));
        manualRegionContents.add(manualRegionPicker, BorderLayout.NORTH);
        final JScrollPane regionScroll = new JScrollPane(manualRegionContents);
        regionScroll.getVerticalScrollBar().setUnitIncrement(18);
        regionScroll.setMinimumSize(new Dimension(INSPECTOR_MINIMUM_WIDTH, 320));
        regionScroll.setPreferredSize(new Dimension(INSPECTOR_PREFERRED_WIDTH, 600));
        exportService.ifPresent(service -> {
            exportPanel = new SourceSpaceExportPanel(
                    controller, service, this.sourceName,
                    this::showAlignmentInspector);
            exportPanel.setPreferredSize(new Dimension(
                    INSPECTOR_PREFERRED_WIDTH, 650));
            exportPanel.setMinimumSize(new Dimension(
                    INSPECTOR_MINIMUM_WIDTH, 420));
            inspectorSurface.add(exportPanel, "export");
        });
        inspectorSurface.add(regionScroll, "manualRegion");
        final JSplitPane split = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT,
                canvasHost(),
                inspectorSurface);
        split.setResizeWeight(1);
        split.setContinuousLayout(true);
        workflowSurface.add(split, "review");
        add(workflowSurface, BorderLayout.CENTER);
        wireActions();
        setWorkflowStage(ReviewWorkflowStage.SETUP_AND_PLANE);
    }

    private static ReviewerRoiSession defaultManualRoiSession(
            final ReviewController controller) {
        final PreviewMapping mapping = Objects.requireNonNull(
                controller, "controller").state().basis().previewMapping();
        return new ReviewerRoiSession(
                "Section 1", mapping.sourceWidth(), mapping.sourceHeight());
    }

    public void setManualRegionMode(final boolean enabled) {
        if (manualRegionMode == enabled) return;
        manualRegionMode = enabled;
        canvas.setManualRegionMode(enabled);
        canvasToolbar.setVisible(!enabled);
        manualRegionToolbar.setVisible(enabled);
        fixedFooter.setVisible(!enabled);
        canvasFooter.setVisible(!enabled);
        if (enabled) {
            manualRegionContents.add(manualRoiEditor.simpleRegionControls(), BorderLayout.CENTER);
            setWorkflowStage(ReviewWorkflowStage.STRUCTURE, false);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            canvas.setBoxSelectionEnabled(false);
            canvas.setRegionInspectionEnabled(false);
            if (latestModel != null) {
                manualRegionPicker.updateModel(latestModel);
                manualRoiEditor.updateModel(latestModel);
            }
        }
        showAlignmentInspector();
        if (!enabled && latestModel != null) render(latestModel);
        revalidate();
        repaint();
    }

    private ReviewerRoiSide defaultManualRoiSide() {
        if (manualRegionMode) return manualRegionPicker.side();
        if (activeAtlasRight.isSelected()) {
            return ReviewerRoiSide.RIGHT;
        }
        if (latestModel != null) {
            return switch (latestModel.observedHemisphere()) {
                case LEFT -> ReviewerRoiSide.LEFT;
                case RIGHT -> ReviewerRoiSide.RIGHT;
                case BOTH -> ReviewerRoiSide.BILATERAL;
                case UNSURE -> ReviewerRoiSide.LEFT;
            };
        }
        return ReviewerRoiSide.LEFT;
    }

    private boolean disjoinedMode() {
        return latestModel != null && latestModel.reviewState().content()
                .reviewSectionMode() == ReviewSectionMode.DISJOINED;
    }

    private void runCanvasEdit(
            final String title,
            final Runnable edit) {
        try {
            edit.run();
        } catch (final RuntimeException error) {
            showError(title, messageOf(error));
        }
    }

    public void setCloseHandler(final Runnable handler) {
        closeHandler = Objects.requireNonNull(handler, "handler");
    }

    public ReviewCanvas canvas() {
        return canvas;
    }

    /**
     * Dispatches the review-window keyboard Undo to the history owned by the
     * visible workflow stage. Draw ROIs has an independent source-coordinate
     * history, so a missing ROI entry must never fall through to atlas history.
     */
    boolean undoForShortcut(final Component focusOwner) {
        if (SwingReviewWindow.isEditableTextFocus(focusOwner)) {
            return false;
        }
        if (workflowStage == ReviewWorkflowStage.STRUCTURE) {
            if (!manualRoiSession.canUndo()) {
                return false;
            }
            manualRoiSession.undo();
            return true;
        }
        if (latestModel == null || !latestModel.canUndo()) {
            return false;
        }
        controller.undo();
        return true;
    }

    /** See {@link #undoForShortcut(Component)} for the stage routing rule. */
    boolean redoForShortcut(final Component focusOwner) {
        if (SwingReviewWindow.isEditableTextFocus(focusOwner)) {
            return false;
        }
        if (workflowStage == ReviewWorkflowStage.STRUCTURE) {
            if (!manualRoiSession.canRedo()) {
                return false;
            }
            manualRoiSession.redo();
            return true;
        }
        if (latestModel == null || !latestModel.canRedo()) {
            return false;
        }
        controller.redo();
        return true;
    }

    private void updateContextUndo() {
        final boolean roi = workflowStage == ReviewWorkflowStage.STRUCTURE;
        toolbarUndo.setText(roi ? "ROI Undo" : "Alignment Undo");
        toolbarRedo.setText(roi ? "ROI Redo" : "Alignment Redo");
        toolbarUndo.setEnabled(roi ? manualRoiSession.canUndo()
                : latestModel != null && latestModel.canUndo() && !controller.manualWarpCalculationRunning());
        toolbarRedo.setEnabled(roi ? manualRoiSession.canRedo()
                : latestModel != null && latestModel.canRedo() && !controller.manualWarpCalculationRunning());
        toolbarUndo.setToolTipText(roi ? "Undo the last edit to your ROIs" : "Undo the last alignment edit");
        toolbarRedo.setToolTipText(roi ? "Redo an ROI edit" : "Redo an alignment edit");
        compactMeasured(toolbarUndo); compactMeasured(toolbarRedo);
    }

    public void setDisplayGeometryBlocked(final boolean blocked) {
        restoreDisplayControlStates();
        displayGeometryBlocked = blocked;
        manualRegionPicker.setBlocked(blocked);
        manualRoiEditor.setDisplayGeometryBlocked(blocked);
        if (exportPanel != null) exportPanel.setDisplayGeometryBlocked(blocked);
        if (blocked) disableGeometryControls(this);
        else if (latestModel != null) render(latestModel);
    }

    public JComponent projectViewControls() { return viewPopup; }

    private void restoreDisplayControlStates() {
        displayEnabledStates.forEach(JComponent::setEnabled); displayEnabledStates.clear();
    }

    private void disableGeometryControls(final Component component) {
        if (component instanceof JComponent displayOnly && Boolean.TRUE.equals(displayOnly.getClientProperty("displayOnlyControl"))) return;
        if (component instanceof javax.swing.AbstractButton || component instanceof JComboBox<?>
                || component instanceof JSpinner || component instanceof JSlider || component instanceof javax.swing.text.JTextComponent) {
            final JComponent control = (JComponent) component;
            displayEnabledStates.put(control, control.isEnabled()); control.setEnabled(false);
        }
        if (component instanceof java.awt.Container container) for (Component child : container.getComponents()) disableGeometryControls(child);
    }

    public org.atlasalign.plugin.project.ReviewUiState captureProjectUi() {
        stageDotSelections.put(workflowStage, canvas.selectedDotIds());
        stageSelectionModes.put(workflowStage, selectDotsTool.isSelected());
        return new org.atlasalign.plugin.project.ReviewUiState(workflowStage, canvas.interactionTool(),
                canvas.comparisonMode(), canvas.viewport(), canvas.landmarkLabelsVisible(),
                canvas.deformationGridVisible(), canvas.displacementLinesVisible(), canvas.singleTissuePane(),
                canvas.selectedRegionColor().getRGB(), canvas.dimRegionColor().getRGB(), canvas.regionStrokeWidth(),
                canvas.overlayOpacity(), canvas.aspectRatioLocked(), canvas.outerBoundariesOnly(),
                canvas.activeHemisphereSide(), controller.selectedRegionId(), controller.showAtlasAnatomy(), canvas.placementTool(), canvas.sectionOutlineDraft(),
                new org.atlasalign.plugin.project.ReviewWorkspaceState(
                        setupAtlasBrowser.preferenceSnapshot(), manualRoiEditor.captureTrimWorkspace(),
                        stageDotSelections, stageSelectionModes, manualRegionMode, manualRegionPicker.side()));
    }

    public void restoreProjectUi(final org.atlasalign.plugin.project.ReviewUiState saved) {
        // Restoring a visible stage is not a new user entry. In particular,
        // saved Border drafts must wait for an explicit recalculation, and the
        // verified atlas plane may still be loading when this method runs.
        setManualRegionMode(saved.workspace().manualRegionMode());
        manualRegionPicker.setSide(saved.workspace().manualRegionSide());
        setWorkflowStage(manualRegionMode ? ReviewWorkflowStage.STRUCTURE : saved.stage(), false);
        final boolean safeInteriorRestore = saved.stage()
                == ReviewWorkflowStage.INTERIOR;
        final ReviewCanvas.InteractionTool restoredTool = safeInteriorRestore
                ? ReviewCanvas.InteractionTool.POINTS : saved.tool();
        if (safeInteriorRestore) {
            closeAdvancedInterior();
        }
        canvas.setInteractionTool(restoredTool);
        canvas.setComparisonMode(saved.comparison());
        landmarkControls.setVisible(!safeInteriorRestore
                && saved.stage() == ReviewWorkflowStage.INTERIOR
                && saved.tool() == ReviewCanvas.InteractionTool.LANDMARKS);
        panTool.setSelected(restoredTool == ReviewCanvas.InteractionTool.PAN);
        transformTool.setSelected(restoredTool == ReviewCanvas.InteractionTool.TRANSFORM);
        borderTool.setSelected(restoredTool == ReviewCanvas.InteractionTool.BORDER);
        pointsTool.setSelected(restoredTool == ReviewCanvas.InteractionTool.POINTS
                || restoredTool == ReviewCanvas.InteractionTool.LANDMARKS);
        canvas.setLandmarkLabelsVisible(saved.landmarkLabels());
        canvas.setDeformationGridVisible(saved.deformationGrid()); canvas.setDisplacementLinesVisible(saved.displacementLines());
        canvas.setSingleTissuePane(manualRegionMode || safeInteriorRestore
                || saved.singleTissuePane());
        canvas.setRegionStyle(new Color(saved.selectedGuideArgb(), true), new Color(saved.dimGuideArgb(), true), saved.regionStrokeWidth());
        canvas.setOverlayOpacity(saved.overlayOpacity()); canvas.setAspectRatioLocked(saved.aspectRatioLocked());
        canvas.setOuterBoundariesOnly(saved.outerBoundariesOnly()); canvas.setActiveHemisphereSide(saved.activeSide());
        canvas.setPlacementTool(saved.placementTool()); lockAspectRatio.setSelected(saved.aspectRatioLocked()); outerBoundaries.setSelected(saved.outerBoundariesOnly());
        showPointLabels.setSelected(saved.landmarkLabels()); showDeformationGrid.setSelected(saved.deformationGrid());
        showDisplacementLines.setSelected(saved.displacementLines()); overlayOpacity.setValue((int) Math.round(saved.overlayOpacity() * 100));
        guideThickness.setValue(saved.regionStrokeWidth());
        setActiveAtlasSideSelection(saved.activeSide());
        showBefore.setSelected(saved.comparison() == ReviewCanvas.ComparisonMode.BEFORE);
        showAfter.setSelected(saved.comparison() == ReviewCanvas.ComparisonMode.AFTER);
        showCompare.setSelected(saved.comparison() == ReviewCanvas.ComparisonMode.COMPARE);
        controller.restoreSelectedRegion(saved.selectedRegionId()); controller.setShowAtlasAnatomy(saved.showAtlasAnatomy());
        canvas.restoreViewport(saved.viewport());
        canvas.restoreSectionOutlineDraft(saved.sectionOutlineDraft());
        sectionOutlineMode.setSelectedItem(saved.sectionOutlineDraft().freehand() ? "Freehand" : "Polygon");
        canvas.setSectionOutlineDraftVisible(saved.stage() == ReviewWorkflowStage.SETUP_AND_PLANE);
        setupAtlasBrowser.restorePreferences(saved.workspace().regions());
        roiAtlasBrowser.restorePreferences(saved.workspace().regions());
        manualRoiEditor.restoreTrimWorkspace(saved.workspace().trim());
        stageDotSelections.clear(); stageDotSelections.putAll(saved.workspace().selectedDots());
        stageSelectionModes.clear(); stageSelectionModes.putAll(saved.workspace().selectionModes());
        final boolean selecting = stageSelectionModes.getOrDefault(saved.stage(), false);
        selectDotsTool.setSelected(selecting); canvas.setBoxSelectionEnabled(selecting);
        canvas.restoreSelectedDotIds(stageDotSelections.getOrDefault(saved.stage(), java.util.Set.of()));
    }

    String landmarkCaptureStatusTextForTests() {
        return landmarkCaptureStatus.getText();
    }

    String compactStatusTextForTests() {
        return compactStatus.getText();
    }

    ReviewerRoiSession manualRoiSessionForTests() {
        return manualRoiSession;
    }

    Optional<String> selectedGuideAcronymForTests() {
        return latestModel == null ? Optional.empty()
                : latestModel.selectedAtlasRegion()
                        .map(SelectedAtlasRegion::acronym);
    }

    boolean selectedGuideContourPresentForTests() {
        return latestModel != null && latestModel.selectedAtlasContour()
                .map(SelectedAtlasContour::isPresent).orElse(false);
    }

    @Override public void addNotify() { super.addNotify(); calculationTimer.start(); }
    @Override public void removeNotify() { calculationTimer.stop(); super.removeNotify(); }

    private void restoreCanvasStageTool() {
        canvas.setInteractionTool(workflowStage == ReviewWorkflowStage.BORDER
                ? ReviewCanvas.InteractionTool.BORDER
                : workflowStage == ReviewWorkflowStage.SETUP_AND_PLANE || workflowStage == ReviewWorkflowStage.MATCH
                ? ReviewCanvas.InteractionTool.TRANSFORM : ReviewCanvas.InteractionTool.POINTS);
    }

    private void refreshCalculationProgress() {
        final var progress = controller.calculationProgress();
        final boolean running = controller.manualWarpCalculationRunning()
                || latestModel != null && latestModel.boundaryWarp().loading();
        calculationRow.setVisible(running);
        cancelCalculation.setVisible(running);
        cancelCalculation.setEnabled(running);
        if (!running) {
            calculationBar.setIndeterminate(false);
            calculationBar.setValue(0);
            calculationBar.setString("");
            calculationDetail.setText(" ");
            calculationDetail.setToolTipText(null);
            return;
        }
        if (progress.running() && !progress.task().isEmpty()) {
            calculationBar.setIndeterminate(false);
            calculationBar.setValue(progress.percent());
            calculationBar.setString(progress.task() + " " + progress.percent() + "%");
            calculationDetail.setText(progress.phase() + String.format(Locale.ROOT, " · %.1f s", progress.elapsedSeconds()));
            calculationDetail.setToolTipText(calculationDetail.getText());
        } else {
            calculationBar.setIndeterminate(true);
            calculationBar.setString("Preparing calculation");
            calculationDetail.setText("Preparing points and constraints");
        }
    }

    private void refreshWorkflowNotice() {
        if (latestModel == null) return;
        final var model = latestModel;
        final var progress = controller.calculationProgress();
        if (lastFailureTitle != null && (model.reviewState().contentRevision() != lastFailureRevision
                || progress.generation() != lastFailureGeneration)) {
            lastFailureTitle = null;
        }
        if (lastFailureTitle != null) {
            workflowNotice.showNotice(lastFailureTitle,
                    "Your last completed result is unchanged. Read Details, then adjust the request and try again.",
                    lastFailureMessage, true);
            return;
        }
        if (newSectionNeedsShapeReview && workflowStage == ReviewWorkflowStage.SETUP_AND_PLANE) {
            workflowNotice.showNotice("Choose the section shape",
                    "Too little tissue is visible to tell whether both halves are present. Choose Full, Half or Disjoined under Section, check the placement, then select Border.",
                    "", false);
            return;
        }
        final var border = model.boundaryWarp();
        if (border.previewFailed()) {
            final String failedSides = boundaryFailureSideNames(border);
            final String heading = failedSides.isBlank()
                    ? "Border preview stopped"
                    : "Border preview stopped on " + failedSides;
            final String details = boundaryFailureDetails(border, model);
            workflowNotice.showNotice(heading,
                    "The applied atlas is unchanged. Adjust the affected side's dots, then choose Preview warp again.",
                    details, true);
            return;
        }
        // A recheck flag can belong to an archived draft, including after
        // Interior edits. It does not invalidate the installed alignment.
        // Prompt only while editing a draft that actually needs a new preview.
        if (workflowStage == ReviewWorkflowStage.BORDER && !border.loading()
                && (border.primary().hasUnappliedChanges() || border.secondary().hasUnappliedChanges())) {
            workflowNotice.showNotice("Border draft needs a preview before Apply",
                    "Your applied alignment is unchanged. To use these Border changes, click Preview warp, inspect the result, then Apply warp.",
                    border.message().orElse("Your edited points and ignored edges are retained. You can keep the applied alignment without applying this draft."), false);
            return;
        }
        final var changedGuides = manualRoiSession.snapshot().rois().stream()
                .filter(roi -> roi.guideLink().filter(guide -> guide.coronalLevel() != model.coronalLevel()
                        || guide.alignmentRevision() != model.reviewState().contentRevision()
                        || !guide.atlasIdentityHash().equals(model.reviewState().basis().atlas().identitySha256())).isPresent())
                .map(org.atlasalign.application.roi.ReviewerRoi::name).toList();
        if (!changedGuides.isEmpty() && (workflowStage == ReviewWorkflowStage.STRUCTURE
                || workflowStage == ReviewWorkflowStage.ACCEPT_EXPORT)) {
            workflowNotice.showNotice("Atlas guide changed - check your copied ROIs",
                    "Your ROI shapes stayed where you drew them. Compare them with the tissue before exporting.",
                    "ROIs to check:\n" + String.join("\n", changedGuides), false);
            return;
        }
        final String previewDistortion = border.completePreview()
                ? candidateBoundaryDistortionDetails(border) : "";
        final String installedDistortion = installedBoundaryDistortionDetails(model);
        if (!previewDistortion.isBlank() || !installedDistortion.isBlank()) {
            final String body = !previewDistortion.isBlank()
                    ? "The green border preview passed the no-fold check, but parts may stretch or compress strongly. Inspect internal outlines before applying."
                    : "The applied border passed the no-fold check, but parts may stretch or compress strongly. Inspect internal outlines before accepting.";
            final String details = joinDetails(
                    previewDistortion.isBlank() ? "" : "Preview advisory flags:\n" + previewDistortion,
                    installedDistortion.isBlank() ? "" : "Installed advisory flags:\n" + installedDistortion);
            workflowNotice.showNotice("Large border distortion - review the anatomy",
                    body, details, false);
            return;
        }
        workflowNotice.setVisible(false);
    }

    @Override
    public void render(final ReviewViewModel model) {
        restoreDisplayControlStates();
        updating = true;
        try {
            latestModel = model;
            if (manualRegionMode) {
                canvas.setModel(model);
                manualRegionPicker.updateModel(model);
                manualRoiEditor.updateModel(model);
                manualRoiEditor.refreshExportReadiness();
                return;
            }
            updateRegionBrowsers(model);
            refreshCalculationProgress();
            final boolean interiorCalculationRunning =
                    controller.manualWarpCalculationRunning();
            canvas.setModel(model);
            fitNewBoundaryFailureLocation(model);
            canvas.setManualWarpCalculationPending(
                    interiorCalculationRunning);
            selectDotsTool.setEnabled(!interiorCalculationRunning && !model.boundaryWarp().loading()
                    && (workflowStage == ReviewWorkflowStage.BORDER || workflowStage == ReviewWorkflowStage.INTERIOR
                    || workflowStage == ReviewWorkflowStage.STRUCTURE));
            manualRoiEditor.updateModel(model);
            if (guidedManualPanel != null) {
                guidedManualPanel.updateModel(model);
            }
            if (!levelSlider.getValueIsAdjusting()) levelSlider.setValue(model.coronalLevel());
            setWrappedLabelText(levelLabel, wrappedHtml(String.format(
                    Locale.ROOT,
                    "Atlas level %d — %d µm from anterior origin (not bregma)",
                    model.coronalLevel(),
                    model.reviewState().content().coronalLevel()
                            .anteriorOriginMicrometers())));
            final AtlasPlaneTilt tilt = model.reviewState().content()
                    .atlasPlaneTilt();
            if (!sagittalTiltSlider.getValueIsAdjusting()) sagittalTiltSlider.setValue((int) Math.round(
                    tilt.sagittalDegrees()));
            if (!horizontalTiltSlider.getValueIsAdjusting()) horizontalTiltSlider.setValue((int) Math.round(
                    tilt.horizontalDegrees()));
            leftRightTiltValue.setValue(tilt.sagittalDegrees());
            topBottomTiltValue.setValue(tilt.horizontalDegrees());
            cuttingPlaneDiagram.setTilt(tilt);
            showAtlasAnatomy.setSelected(model.showAtlasAnatomy());
            tiltLabel.setText("Left–right cutting tilt (°)");
            horizontalTiltLabel.setText("Top–bottom cutting tilt (°)");
            setWrappedLabelText(initialProposal, initialProposalText(model.reviewState().basis()));
            setWrappedLabelText(setupPlaneOrigin, wrappedHtml(setupPlaneOriginText(model), 260));
            setWrappedLabelText(
                    automaticGuidance, automaticPlaneGuidance(model));
            automaticProvenance.setText(
                    automaticProvenanceText(model));
            automaticProvenance.setCaretPosition(0);
            setWrappedLabelText(previewContrast, wrappedHtml(String.format(
                    Locale.ROOT,
                    "Display-only contrast: %.3f to %.3f (%s); "
                            + "source unchanged",
                    model.preview().displayWindow().lower(),
                    model.preview().displayWindow().upper(),
                    displayStrategyText(model.preview()
                            .displayWindow().strategy()))));
            selectOrientation(model.orientation());
            selectHemisphere(model.observedHemisphere());
            final ReviewSectionMode renderedMode = model.reviewState()
                    .content().reviewSectionMode();
            updateHalfFitSideSuggestion(model, renderedMode);
            sectionMode.setSelectedItem(renderedMode);
            final boolean clip = model.reviewState().content()
                    .tissueClippingEnabled();
            final boolean manual = model.reviewState().content()
                    .workflowMode().permitsManualEdits();
            // Automatic review has only the Accept/Refine entry card.  The
            // numbered wizard starts at Setup only after the reviewer enters
            // manual refinement.  Keeping the stored manual stage untouched
            // also makes a later automatic render unable to trigger a stage
            // activation side effect (such as seeding local controls).
            stageInspectorCards.show(stageInspector,
                    manual ? workflowStage.cardKey()
                            : ReviewWorkflowStage.ACCEPT_EXPORT.cardKey());
            tissueClipping.setSelected(clip);
            canvas.setTissueClippingEnabled(clip);
            final boolean cropAvailable = model.reviewState().content()
                    .reviewedTissueSupport().isPresent();
            tissueClipping.setEnabled(manual && cropAvailable);
            editTissueCrop.setEnabled(manual && cropAvailable);
            if (!cropAvailable && editTissueCrop.isSelected()) {
                editTissueCrop.setSelected(false);
                canvas.setTissueSupportEditing(false);
            }
            lastRenderedSectionMode = renderedMode;
            setActiveAtlasSideSelection(canvas.activeHemisphereSide());
            setHemisphereEnabled(model);
            setEnabledRecursively(manualPanel, manual);
            setEnabledRecursively(landmarkPanel, manual);
            // The recursive workflow gate must not erase the stricter
            // geometry/orientation-specific laterality choices.
            setHemisphereEnabled(model);
            guidedManualWizard.setEnabled(manual);
            refineManually.setEnabled(model.reviewState().content()
                    .workflowMode() == ReviewWorkflowMode.AUTOMATIC_REVIEW);
            refineManually.setText(manual
                    ? "Manual refinement active"
                    : "Refine manually");
            undo.setEnabled(model.canUndo() && !interiorCalculationRunning);
            redo.setEnabled(model.canRedo() && !interiorCalculationRunning);
            reset.setEnabled(model.canReset() && !interiorCalculationRunning);
            updateContextUndo();
            toolbarReset.setEnabled(model.canReset()
                    && !interiorCalculationRunning);
            makeAtlasUpright.setEnabled(controller.canMakeAtlasUpright());
            autoFitSection.setEnabled(controller.canAutoFitToSection());
            cancelSetupFit.setVisible(controller.setupFitRunning());
            makeAtlasUpright.setVisible(!controller.setupFitRunning());
            setWrappedLabelText(setupFitStatus, wrappedHtml(controller.setupFitStatus()));
            setupFitStatus.setToolTipText(controller.setupFitStatus());
            toolbarBack.setEnabled(manual
                    && (workflowStage.index() > 0
                            || exportInspectorVisible));
            toolbarNext.setEnabled(manual && !interiorCalculationRunning
                    && !controller.setupFitRunning()
                    && workflowStage != ReviewWorkflowStage.ACCEPT_EXPORT
                    && !exportInspectorVisible);
            toolbarSkip.setEnabled(manual && !interiorCalculationRunning
                    && workflowStage != ReviewWorkflowStage.SETUP_AND_PLANE
                    && workflowStage != ReviewWorkflowStage.ACCEPT_EXPORT
                    && !exportInspectorVisible);
            updateStageSkipLabel();
            updateWorkflowStepButtons(manual,
                    interiorCalculationRunning || controller.setupFitRunning());
            toolbarAccept.setText(model.accepted()
                    && exportPanel != null ? "Atlas export" : "Atlas Accept");
            final boolean boundaryFitActive = model.boundaryFit().active();
            final boolean boundaryWarpActive = model.boundaryWarp().active();
            final boolean boundaryFitEditing = boundaryFitActive
                    && workflowStage == ReviewWorkflowStage.MATCH;
            final boolean boundaryWarpEditing = boundaryWarpActive
                    && workflowStage == ReviewWorkflowStage.BORDER;
            toolbarAccept.setEnabled(!interiorCalculationRunning
                    && (!model.accepted()
                    || exportPanel != null) && !boundaryFitEditing
                    && !boundaryWarpEditing);
            warnings.setSelected(model.warningsAcknowledged());
            accept.setEnabled(!interiorCalculationRunning
                    && !model.accepted() && !boundaryFitEditing
                    && !boundaryWarpEditing);
            revoke.setEnabled(model.accepted());
            acceptance.setText(model.accepted()
                    ? "ACCEPTED — current verified revision"
                    : "PENDING — no accepted alignment");
            acceptance.setForeground(model.accepted()
                    ? new Color(0, 115, 45)
                    : new Color(150, 70, 0));
            if (!model.accepted() && exportInspectorVisible) {
                if (exportPanel != null) {
                    exportPanel.acceptanceInvalidated();
                } else {
                    showAlignmentInspector();
                }
            }
            confidence.setText(confidenceText(model));
            landmarkTable.setText(landmarkTableText(model));
            setEnabledRecursively(interactionToolbar, manual);
            final int fitPairs = model.reviewState().content()
                    .activeGenericFitLandmarks().size();
            final int checkPairs = model.reviewState().content()
                    .activeCheckLandmarks().stream()
                    .filter(pair -> pair.anatomicalHandleMetadata().isEmpty())
                    .toList().size();
            final boolean localWarp = model.reviewState().content()
                    .localWarp().isPresent();
            final boolean hemisphereWarp = model.reviewState().content()
                    .hemisphereWarp().isPresent();
            final boolean sidePlacement = !model.reviewState().content()
                    .manualSidePlacement().isIdentity();
            final boolean deformingWarp = localWarp || hemisphereWarp;
            final boolean anyLocalWarp = deformingWarp || sidePlacement;
            final boolean outerBorderLocked = outerBorderLocked(model);
            final String lockedFitExplanation = outerBorderLocked
                    ? "Outer border locked. Return to Setup and clear or Undo the warp before global fitting."
                    : null;
            final String points = fitPairs == 1 ? " point" : " points";
            fitLandmarks.setText("Fit similarity (" + fitPairs
                    + points + ")");
            fitLandmarksAffine.setText("Fit global affine (" + fitPairs
                    + points + ")");
            fitLandmarksToolbar.setText("Fit sim (" + fitPairs + ")");
            fitLandmarksLocalWarp.setText("Fit generic local warp ("
                    + fitPairs + " FIT)");
            fitLocalWarpToolbar.setText("Fit generic local (" + fitPairs
                    + ")");
            fitLandmarks.setEnabled(
                    manual && !outerBorderLocked && fitPairs >= 2);
            fitLandmarksToolbar.setEnabled(
                    manual && !outerBorderLocked && fitPairs >= 2);
            fitLandmarksAffine.setEnabled(
                    manual && !outerBorderLocked && fitPairs >= 3);
            fitLandmarksLocalWarp.setEnabled(
                    manual && !outerBorderLocked && fitPairs >= 4
                    && !anyLocalWarp);
            fitLocalWarpToolbar.setEnabled(
                    manual && !outerBorderLocked && fitPairs >= 4
                    && !anyLocalWarp);
            clearLocalWarp.setEnabled(manual && anyLocalWarp
                    && !outerBorderLocked);
            toolbarClearWarp.setEnabled(manual && anyLocalWarp
                    && workflowStage
                            == ReviewWorkflowStage.SETUP_AND_PLANE);
            fitLandmarks.setToolTipText(lockedFitExplanation);
            fitLandmarksToolbar.setToolTipText(lockedFitExplanation);
            fitLandmarksAffine.setToolTipText(lockedFitExplanation);
            fitLandmarksLocalWarp.setToolTipText(lockedFitExplanation);
            fitLocalWarpToolbar.setToolTipText(lockedFitExplanation);
            clearLocalWarp.setToolTipText(lockedFitExplanation);
            toolbarClearWarp.setToolTipText(outerBorderLocked
                    && workflowStage != ReviewWorkflowStage.SETUP_AND_PLANE
                    ? "Outer border locked. Return to Setup to intentionally clear the alignment."
                    : null);
            final boolean sideHandlesReady = manual
                    && model.orientation().confirmed()
                    && model.selectedAtlasContour()
                    .map(SelectedAtlasContour::isPresent).orElse(false);
            final boolean sideMeshReady = manual
                    && model.orientation().confirmed()
                    && !controller.boundaryWarpState().loading();
            final boolean halfMode = renderedMode == ReviewSectionMode.HALF;
            final Optional<ManualHemisphereWarp2D.AtlasSide> visibleHalfSide =
                    suggestedHalfFitSide(model);
            final boolean remnantIncluded = includeOppositeHalfRemnant
                    .isSelected();
            activeAtlasLeft.setEnabled(sideMeshReady
                    && !interiorCalculationRunning && (!halfMode
                    || visibleHalfSide.filter(side -> side
                            == ManualHemisphereWarp2D.AtlasSide.LEFT)
                            .isPresent()
                    || remnantIncluded));
            activeAtlasRight.setEnabled(sideMeshReady
                    && !interiorCalculationRunning && (!halfMode
                    || visibleHalfSide.filter(side -> side
                            == ManualHemisphereWarp2D.AtlasSide.RIGHT)
                            .isPresent()
                    || remnantIncluded));
            if (halfMode && !remnantIncluded && visibleHalfSide.isPresent()) {
                setActiveAtlasSideSelection(visibleHalfSide.orElseThrow());
                canvas.setActiveHemisphereSide(visibleHalfSide.orElseThrow());
            }
            updateToolSensitiveActionEnablement(model);
            resuggestBoundary.setEnabled(sideMeshReady
                    && model.reviewState().basis().segmentation().isPresent());
            drawTissueCrop.setEnabled(manual);
            finishTissueCrop.setEnabled(manual
                    && canvas.tissueSupportTracing()
                    && canvas.tissueSupportTracePoints().size()
                            >= org.atlasalign.application
                                    .ReviewedTissueSupport
                                    .MINIMUM_CONTROLS_PER_COMPONENT);
            cancelTissueCropDraw.setEnabled(manual
                    && canvas.tissueSupportTracing());
            skipInteriorStage.setEnabled(manual);
            updateHandleButtonLabels();
            seedAtlasLeftHandles.setToolTipText(
                    "Create or replace a dense Fiji-style editable outline for the selected structure on the active atlas side");
            clearSelectedStructure.setToolTipText(
                    "Remove only the selected acronym's controls on the active atlas side");
            updateInteriorDots.setToolTipText(
                    "Replace the regular interior grid with this many dots on each supported side");
            transformTool.setEnabled(manual
                    && !localWarp && !hemisphereWarp);
            final boolean halfFitSideReady = renderedMode
                    != ReviewSectionMode.HALF
                    || suggestedHalfFitSide(model).isPresent();
            borderTool.setEnabled(manual && !localWarp
                    && !boundaryFitEditing && model.orientation().confirmed()
                    && halfFitSideReady && cropAvailable
                    && model.atlasPlane().isPresent()
                    && !model.atlasPlaneLoading());
            pointsTool.setEnabled(manual && !boundaryFitEditing
                    && !boundaryWarpEditing);
            sectionMode.setEnabled(manual);
            if ((localWarp || hemisphereWarp)
                    && transformTool.isSelected()) {
                pointsTool.setSelected(true);
                canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            } else if (!deformingWarp
                    && workflowStage == ReviewWorkflowStage.SETUP_AND_PLANE && !panTool.isSelected()
                    && !boundaryFitEditing && !boundaryWarpEditing) {
                transformTool.setSelected(true);
                canvas.setInteractionTool(
                        ReviewCanvas.InteractionTool.TRANSFORM);
            }
            setWrappedLabelText(localWarpStatus, wrappedHtml(hemisphereWarp
                    ? hemisphereWarpStatusText(model)
                    : localWarp
                    ? localWarpStatusText(model, fitPairs, checkPairs)
                    : "Reviewer-controlled manual warp inactive. The editable "
                    + "contrast boundary is proposed automatically for eligible full sections."));
            setWrappedLabelText(outlineWarpStatus,
                    outlineWarpStatusText(model));
            renderSelectedTarget(model);
            renderBoundaryFit(model, manual, deformingWarp);
            renderBoundaryWarp(model, manual, localWarp);
            updateInteriorDotStatus(model);
            updateInteriorCalculationControls(manual);
            renderStructureAdjustment(model, manual);
            if (pendingManualWarpMoveRevision >= 0
                    && model.reviewState().contentRevision()
                    > pendingManualWarpMoveRevision
                    && model.reviewState().content().hemisphereWarp()
                            .isPresent()) {
                pendingManualWarpMoveRevision = -1;
            }
            controller.takeManualWarpStatusMessage().ifPresent(message -> {
                setWrappedLabelText(landmarkCaptureStatus,
                        wrappedHtml(message));
                setInteriorActionStatus(message);
            });
            errorStatus.setText(model.atlasPlaneError()
                    .map(value -> "Atlas load: " + value)
                    .orElse(" "));
            manualRoiEditor.refreshExportReadiness();
            setEnabledRecursively(precisionControls, canvas.precisionEditingAvailable());
            precisionControls.setToolTipText(canvas.precisionEditingAvailable() ? "Each Apply is one undoable change; distances use source pixels"
                    : "Placement controls require an editable coarse placement; undo or clear local refinement to return to Setup");
            updateStagePrimary(); updateReviewStates();
            compactStatus.setText(compactStatusText(model));
            compactStatus.setToolTipText(hemisphereWarp
                    ? hemisphereWarpStatusText(model)
                    : "Reviewer controls are manual geometry and never automatic evidence.");
            refreshWorkflowNotice();
        } finally {
            updating = false;
            if (displayGeometryBlocked) disableGeometryControls(this);
        }
        if (newSectionBorderPending) SwingUtilities.invokeLater(this::startNewSectionBorderIfReady);
    }

    @Override
    public void showError(
            final String title,
            final String message) {
        if (title.startsWith("Manual warp")) {
            pendingManualWarpMoveRevision = -1;
        }
        errorStatus.setText(title + ": " + message);
        lastFailureTitle = title;
        lastFailureMessage = message;
        lastFailureRevision = controller.state().contentRevision();
        lastFailureGeneration = controller.calculationProgress().generation();
        refreshWorkflowNotice();
        if (!GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(
                    this,
                    message,
                    title,
                    JOptionPane.WARNING_MESSAGE);
        }
    }

    private void renderBoundaryFit(
            final ReviewViewModel model,
            final boolean manual,
            final boolean deformingWarp) {
        final var state = model.boundaryFit();
        final boolean halfFitSideReady = model.reviewState().content()
                .reviewSectionMode() != ReviewSectionMode.HALF
                || suggestedHalfFitSide(model).isPresent();
        final boolean ready = manual && !deformingWarp
                && model.orientation().confirmed()
                && halfFitSideReady
                && model.reviewState().content().reviewedTissueSupport()
                        .isPresent()
                && model.atlasPlane().isPresent()
                && !model.atlasPlaneLoading();
        suggestBoundaryFit.setText(state.active()
                ? "Resume matching" : "Start matching");
        restartBoundaryFit.setText(state.refitSuggested()
                ? "Match again" : "Restart points");
        transformTool.setText(state.active() ? "Exit match" : "Transform");
        transformTool.setToolTipText(state.active()
                ? "Discard the uncommitted border matches and return to manual Transform"
                : "Drag corners or side handles to resize; hold Shift to keep proportions; clear local warp before returning");
        suggestBoundaryFit.setEnabled(ready && !state.loading());
        restartBoundaryFit.setEnabled(ready && state.draft().isPresent()
                && !state.loading());
        skipBoundaryFitStage.setEnabled(manual && !state.loading());
        state.draft().ifPresent(draft ->
                boundaryFitSeparateAxes.setSelected(draft.request()
                        .model() == BoundaryFitModel.ORTHOGONAL_XY));
        boundaryFitSeparateAxes.setEnabled(ready && !state.loading());
        applyBoundaryFit.setEnabled(state.candidate().isPresent()
                && !state.loading());
        cancelBoundaryFit.setEnabled(state.active());
        final String message = state.message().orElse(ready
                ? "Optional: match to cyan, or click farther away for an exact torn-edge point; clipping stays cyan"
                : deformingWarp
                ? "Clear or Undo local warp before border fitting"
                : "Confirm the plane, orientation, tissue crop, and Half laterality");
        setWrappedLabelText(boundaryFitStatus, wrappedHtml(message));
        boundaryFitStatus.setToolTipText(message);
        state.draft().flatMap(draft -> draft.activeAnchorId())
                .ifPresent(identifier ->
                        selectedBoundaryFitMatchId = identifier);
        if (selectedBoundaryFitMatchId != null && state.draft().stream()
                .flatMap(draft -> draft.anchors().stream())
                .noneMatch(anchor -> anchor.id().equals(
                        selectedBoundaryFitMatchId))) {
            selectedBoundaryFitMatchId = null;
        }
        updateBoundaryFitSelectionButtons();
        updateBoundaryFitPanelVisibility();
    }

    private void renderBoundaryWarp(
            final ReviewViewModel model,
            final boolean manual,
            final boolean genericLocalWarp) {
        final var state = model.boundaryWarp();
        final boolean stacked = model.reviewState().content().hasStackedPieceFit();
        final boolean halfFitSideReady = model.reviewState().content()
                .reviewSectionMode() != ReviewSectionMode.HALF
                || suggestedHalfFitSide(model).isPresent();
        final boolean ready = manual && !genericLocalWarp && !stacked
                && halfFitSideReady
                && model.orientation().confirmed()
                && model.reviewState().content().reviewedTissueSupport()
                        .isPresent()
                && model.atlasPlane().isPresent()
                && !model.atlasPlaneLoading();
        updateBoundaryWarpButtonLabel();
        suggestBoundaryWarpPairs.setText("Edit border points");
        suggestBoundaryWarpPairs.setEnabled(ready && !state.loading());
        resuggestBoundaryWarpPairs.setEnabled(ready && !state.loading());
        resetBoundaryWarpRequestedMoves.setEnabled(ready
                && state.draft().isPresent() && !state.loading()
                && !state.recheckSuggested());
        skipBoundaryWarpStage.setEnabled(manual && !state.loading());
        final boolean appliedBorder = hasAppliedBorder(model);
        boundaryControlDensity.setEnabled(!appliedBorder && ready && !state.loading());
        boundaryControlDensity.setToolTipText(appliedBorder
                ? "The applied border mesh is retained. Undo or clear the warp before changing its initial density."
                : "Starting number of editable points on each supported atlas side; 24 gives 48 total in a Full section. Existing authored points are preserved.");
        resuggestBoundaryWarpPairs.setText("Snap & apply now");
        previousBorderDraft.setVisible(!controller.archivedBoundaryWarpDraft().drafts().isEmpty());
        skipBoundaryWarpStage.setText(stacked ? "Continue to Interior" : "Skip changes & continue");
        if (stacked) skipBoundaryWarpStage.setEnabled(true);
        skipBoundaryWarpStage.setToolTipText(appliedBorder
                ? "Continue to Interior with the applied border; discard only the pending Border edits. Atlas Undo still restores earlier applied changes."
                : "Continue to Interior without applying the pending Border edits.");
        compactMeasured(skipBoundaryWarpStage);
        calculateBoundaryWarp.setEnabled(ready && controller.canCalculateBoundaryWarp());
        applyBoundaryWarp.setEnabled(ready && controller.canApplyBoundaryWarp());
        applyBoundaryWarp.setText("Apply warp");
        compactMeasured(applyBoundaryWarp);
        stopBoundaryWarp.setVisible(state.loading());
        stopBoundaryWarp.setEnabled(state.loading());
        stopBoundaryWarp.setToolTipText("Stop calculating and keep your requested points and applied alignment.");
        cancelBoundaryWarp.setVisible(!state.loading());
        cancelBoundaryWarp.setEnabled(state.active() && !state.loading());
        cancelBoundaryWarp.setToolTipText("Discard only the pending Border draft and preview. The applied alignment stays fixed.");
        compactMeasured(cancelBoundaryWarp);
        final boolean half = model.reviewState().content()
                .reviewSectionMode() == ReviewSectionMode.HALF;
        includeOppositeHalfRemnant.setVisible(half);
        includeOppositeHalfRemnant.setSelected(half
                && model.reviewState().content().halfAtlasCoverage()
                        .includesOppositeRemnant());
        includeOppositeHalfRemnant.setEnabled(half && ready
                && !state.loading()
                && controller.boundaryWarpOppositeRemnantAvailable());
        includeOppositeHalfRemnant.setToolTipText(
                controller.boundaryWarpOppositeRemnantAvailable()
                        ? "Also expose local controls for the geometrically supported opposite-side tissue remnant"
                        : "No distributed opposite-side tissue remnant is supported by the current placement");
        final String draftMessage = state.message().orElse(
                state.active() && state.recheckSuggested()
                        ? "Border draft retained — preview it before applying changes"
                        : ready
                        ? "Optional: snap near cyan or place exact torn-edge points; clipping remains unchanged"
                        : "Confirm plane, orientation, crop, and Half laterality");
        final String baseMessage = state.completePreview()
                ? draftMessage + " — preview only; not installed until Apply"
                : draftMessage;
        final boolean rejected = state.previewFailed();
        final String message = rejected
                ? boundaryFailureGuidance(state)
                : baseMessage;
        final String visibleMessage = stacked ? ReviewController.STACKED_BORDER_STATUS : rejected
                ? message + " The current atlas is unchanged."
                : message;
        setWrappedLabelText(boundaryWarpStatus, wrappedHtml(visibleMessage));
        boundaryWarpStatus.setToolTipText(rejected
                ? boundaryFailureDetails(state, model) : message);
        renderBoundarySideStatus(boundaryWarpLeftStatus,
                ManualHemisphereWarp2D.AtlasSide.LEFT, model);
        renderBoundarySideStatus(boundaryWarpRightStatus,
                ManualHemisphereWarp2D.AtlasSide.RIGHT, model);
        selectedBoundaryWarpMatchIds.removeIf(id -> state.drafts().stream()
                .flatMap(request -> request.matches().stream()).noneMatch(match -> match.id().equals(id)));
        updateBoundaryWarpSelectionButtons();
        updateBoundaryFitPanelVisibility();
    }

    private static boolean hasAppliedBorder(final ReviewViewModel model) {
        return model != null && model.reviewState().content().hemisphereWarp()
                .stream().flatMap(warp -> warp.controls().stream())
                .anyMatch(control -> control.origin()
                        == ManualWarpControlOrigin
                                .ATLAS_TISSUE_BOUNDARY_PAIR);
    }

    private static boolean outerBorderLocked(final ReviewViewModel model) {
        return model != null && (model.reviewState().content()
                .outerBorderLocked() || hasAppliedBorder(model));
    }

    private static String boundarySafetyText(
            final ManualWarpSafetyReport report) {
        if (isBetweenDotBorderGap(report)
                && report.measuredValue().isPresent()
                && report.threshold().isPresent()) {
            final StringBuilder gap = new StringBuilder(
                    "Between-dot border gap ")
                    .append(String.format(Locale.ROOT, "%.2f preview px",
                            report.measuredValue().getAsDouble()))
                    .append("; fit tolerance ")
                    .append(String.format(Locale.ROOT, "%.2f preview px",
                            report.threshold().getAsDouble()));
            report.affectedSide().ifPresent(side -> gap.append(" on atlas ")
                    .append(side.name().toLowerCase(Locale.ROOT)));
            report.meshLocation().ifPresent(location -> gap.append(" near preview (")
                    .append(String.format(Locale.ROOT, "%.1f", location.x()))
                    .append(", ")
                    .append(String.format(Locale.ROOT, "%.1f", location.y()))
                    .append(')'));
            return gap.toString();
        }
        final String gate = report.gate().name().toLowerCase(Locale.ROOT)
                .replace('_', ' ');
        final StringBuilder text = new StringBuilder("Limiting ")
                .append(gate);
        if (report.measuredValue().isPresent()
                && report.threshold().isPresent()) {
            final boolean minimum = switch (report.gate()) {
                case DETERMINANT, MINIMUM_SINGULAR_VALUE -> true;
                default -> false;
            };
            text.append(' ').append(String.format(Locale.ROOT, "%.4g",
                    report.measuredValue().getAsDouble()))
                    .append(minimum ? " < " : " > ")
                    .append(String.format(Locale.ROOT, "%.4g",
                            report.threshold().getAsDouble()));
        }
        report.affectedSide().ifPresent(side -> text.append(" on atlas ")
                .append(side.name().toLowerCase(Locale.ROOT)));
        report.meshLocation().ifPresent(location -> text.append(" near (")
                .append(String.format(Locale.ROOT, "%.1f", location.x()))
                .append(", ")
                .append(String.format(Locale.ROOT, "%.1f", location.y()))
                .append(')'));
        return text.toString();
    }

    private static boolean isBetweenDotBorderGap(
            final ManualWarpSafetyReport report) {
        if (report.gate() != org.atlasalign.application.manual
                .ManualWarpSafetyGate.UNKNOWN) {
            return false;
        }
        final String detail = report.detail().toLowerCase(Locale.ROOT);
        return detail.contains("between-dot border curve")
                || detail.contains("border curve gap");
    }

    private static String boundaryFailureGuidance(
            final BoundaryWarpViewState state) {
        final String sides = boundaryFailureSideNames(state);
        final String target = sides.isBlank() ? "the border preview"
                : sides + " border preview";
        return "New border changes were not applied — " + target
                + " stopped. Adjust the affected dots, then preview again.";
    }

    private static String boundaryFailureSideNames(
            final BoundaryWarpViewState state) {
        return state.failedSides().stream()
                .map(side -> "atlas "
                        + side.name().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.joining(" and "));
    }

    private static String boundaryFailureDetails(
            final BoundaryWarpViewState state,
            final ReviewViewModel model) {
        final java.util.List<String> reports = java.util.stream.Stream.of(
                        state.primary(), state.secondary())
                .filter(side -> side.safetyReport().isPresent())
                .map(side -> {
                    final var report = side.safetyReport().orElseThrow();
                    final String name = report.affectedSide()
                            .or(() -> side.draft().map(
                                    request -> request.targetSide()))
                            .map(value -> "Atlas "
                                    + value.name().toLowerCase(Locale.ROOT))
                            .orElse("Border");
                    return name + ": " + boundarySafetyText(report);
                })
                .toList();
        final String failureMessage = state.message().orElse("");
        final String installed = installedBoundaryDistortionDetails(model);
        final String partialPreview = candidateBoundaryDistortionDetails(state);
        return joinDetails(
                reports.isEmpty() ? "" : "Measured safety check:\n"
                        + String.join("\n", reports),
                failureMessage,
                partialPreview.isBlank() ? "" : "Other calculated side advisory flags:\n"
                        + partialPreview,
                installed.isBlank() ? "" : "Existing installed border advisory flags:\n"
                        + installed);
    }

    private static String candidateBoundaryDistortionDetails(
            final BoundaryWarpViewState state) {
        return java.util.stream.Stream.of(state.primary(), state.secondary())
                .flatMap(side -> side.candidate().stream())
                .flatMap(candidate -> candidate.validatedWarp()
                        .distortionWarnings().stream())
                .distinct()
                .map(SwingReviewPanel::boundaryDistortionWarningText)
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String installedBoundaryDistortionDetails(
            final ReviewViewModel model) {
        final var warp = model.reviewState().content().hemisphereWarp()
                .orElse(null);
        if (warp == null || warp.controls().stream().noneMatch(control ->
                control.groupId().equals(BoundaryWarpSolver.GROUP_ID))) {
            return "";
        }
        return warp.distortionWarnings().stream()
                .map(report -> report.affectedSide()
                        .map(side -> "Atlas "
                                + side.name().toLowerCase(Locale.ROOT) + ": ")
                        .orElse("") + boundaryDistortionWarningText(report))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static String joinDetails(final String... sections) {
        return java.util.Arrays.stream(sections)
                .filter(section -> section != null && !section.isBlank())
                .collect(java.util.stream.Collectors.joining("\n\n"));
    }

    private void fitNewBoundaryFailureLocation(
            final ReviewViewModel model) {
        final String identity = model.boundaryWarp().loading() ? ""
                : model.boundaryWarp().safetyReports().stream()
                .filter(report -> report.meshLocation().isPresent())
                .map(Object::toString)
                .collect(java.util.stream.Collectors.joining("|"));
        if (workflowStage == ReviewWorkflowStage.BORDER
                && !identity.isBlank()
                && !identity.equals(lastBoundaryFailureMarkerIdentity)) {
            canvas.fitTissueView();
        }
        lastBoundaryFailureMarkerIdentity = identity;
    }

    private void renderBoundarySideStatus(final JLabel label,
            final ManualHemisphereWarp2D.AtlasSide side,
            final ReviewViewModel model) {
        final BoundaryWarpSideState draft = java.util.stream.Stream.of(
                        model.boundaryWarp().primary(), model.boundaryWarp().secondary())
                .filter(value -> value.draft().map(request -> request.targetSide() == side).orElse(false))
                .findFirst().orElse(null);
        final String previewWarning = draft == null ? "" : candidateAreaWarning(draft, side);
        final String progress = controller.boundaryWarpProgressStatus(side).orElse(null);
        if (progress != null) {
            final String text = progress + previewWarning + installedBoundaryWarning(model, side);
            setWrappedLabelText(label, wrappedHtml(text));
            label.setToolTipText(text);
            return;
        }
        final String sideName = side == ManualHemisphereWarp2D.AtlasSide.LEFT
                ? "Atlas left" : "Atlas right";
        if (draft != null) {
            final var request = draft.draft().orElseThrow();
            final long included = request.matches().stream()
                    .filter(BoundaryFitMatch::included).count();
            final String text;
            if (model.boundaryWarp().loading()) {
                text = sideName + ": calculation running · " + included
                        + "/" + request.matches().size() + " included";
            } else if (draft.safetyReport().isPresent()) {
                text = sideName
                        + ": preview stopped · adjust these dots and preview again";
            } else if (draft.candidate().isPresent()) {
                final var candidate = draft.candidate().orElseThrow();
                text = sideName + ": preview ready · " + included
                        + " points · " + Math.round(candidate.safeStepFraction() * 100)
                        + "% requested move";
            } else {
                text = sideName + ": draft · " + included + "/"
                        + request.matches().size() + " included · calculate before Apply";
            }
            final String withWarning = text + previewWarning + installedBoundaryWarning(model, side);
            setWrappedLabelText(label, wrappedHtml(withWarning));
            label.setToolTipText(withWarning);
            return;
        }

        final var warp = model.reviewState().content().hemisphereWarp().orElse(null);
        if (warp == null || warp.controls().stream().noneMatch(control ->
                control.atlasSide() == side && control.groupId().equals(BoundaryWarpSolver.GROUP_ID))) {
            label.setText(sideName + ": no Border edits");
            label.setToolTipText(sideName + " has no applied Border mesh or saved draft.");
            return;
        }
        final var warnings = warp.distortionWarnings().stream()
                .filter(report -> report.affectedSide().filter(side::equals).isPresent()).toList();
        final String policy = warp.validationPolicy() == ManualWarpValidationPolicy.FLEXIBLE_NONFOLDING
                ? "flexible nonfolding" : "legacy bounded";
        final String text = warnings.isEmpty()
                ? sideName + ": applied · " + policy + " · no advisory distortion flags"
                : sideName + ": applied · " + policy + " · advisory distortion: "
                        + warnings.stream().map(SwingReviewPanel::boundaryDistortionWarningText)
                                .collect(java.util.stream.Collectors.joining("; "));
        setWrappedLabelText(label, wrappedHtml(text));
        label.setToolTipText(text);
    }

    private static String candidateAreaWarning(final BoundaryWarpSideState draft,
            final ManualHemisphereWarp2D.AtlasSide side) {
        if (draft.candidate().isEmpty()) return "";
        final var candidate = draft.candidate().orElseThrow();
        final var warnings = candidate.validatedWarp().distortionWarnings().stream()
                .filter(w -> w.affectedSide().filter(side::equals).isPresent() && w.meshLocation().isPresent())
                .toList();
        if (warnings.isEmpty()) return "";
        // Prefer a direct stretching measurement when several flags describe the same mesh.
        final var warning = warnings.stream().filter(w -> w.gate() ==
                org.atlasalign.application.manual.ManualWarpSafetyGate.MAXIMUM_SINGULAR_VALUE)
                .findFirst().orElse(warnings.get(0));
        final var request = candidate.request();
        return " · " + warning.detail() + " " + org.atlasalign.application.PreviewImageArea.describe(
                warning.meshLocation().orElseThrow(), request.previewWidth(), request.previewHeight());
    }

    private static String installedBoundaryWarning(
            final ReviewViewModel model,
            final ManualHemisphereWarp2D.AtlasSide side) {
        final var warp = model.reviewState().content().hemisphereWarp().orElse(null);
        if (warp == null || warp.controls().stream().noneMatch(control ->
                control.atlasSide() == side && control.groupId().equals(BoundaryWarpSolver.GROUP_ID))) {
            return "";
        }
        final var warnings = warp.distortionWarnings().stream()
                .filter(report -> report.affectedSide().filter(side::equals).isPresent()).toList();
        return warnings.isEmpty() ? "" : " · installed advisory distortion: "
                + warnings.stream().map(SwingReviewPanel::boundaryDistortionWarningText)
                        .collect(java.util.stream.Collectors.joining("; "));
    }

    private static String boundaryDistortionWarningText(
            final ManualWarpSafetyReport report) {
        if (isBetweenDotBorderGap(report)
                && report.measuredValue().isPresent()
                && report.threshold().isPresent()) {
            return "Between-dot border gap "
                    + String.format(Locale.ROOT, "%.2f preview px",
                            report.measuredValue().getAsDouble())
                    + "; fit tolerance "
                    + String.format(Locale.ROOT, "%.2f preview px",
                            report.threshold().getAsDouble());
        }
        final String measureName = switch (report.gate()) {
            case DETERMINANT -> "Strong compression: area ratio ";
            case MINIMUM_SINGULAR_VALUE -> "Directional compression: minimum stretch ratio ";
            case MAXIMUM_SINGULAR_VALUE -> "Local stretching: maximum stretch ratio ";
            case ANISOTROPY -> "Unequal stretching: anisotropy ";
            case DISPLACEMENT -> "Large displacement: pixel distance ";
            default -> report.detail().isBlank() ? "Advisory distortion measurement "
                    : report.detail() + ": ";
        };
        if (report.measuredValue().isEmpty() || report.threshold().isEmpty()) {
            return report.detail().isBlank() ? measureName.trim() : report.detail();
        }
        return measureName + String.format(Locale.ROOT, "%.3f",
                report.measuredValue().getAsDouble())
                + "; warning threshold " + String.format(Locale.ROOT, "%.3f", report.threshold().getAsDouble())
                + report.meshLocation().map(point -> String.format(Locale.ROOT,
                        " near preview (%.0f, %.0f)", point.x(), point.y())).orElse("");
    }

    private void renderStructureAdjustment(
            final ReviewViewModel model,
            final boolean manual) {
        final StructureAdjustmentViewState state =
                model.structureAdjustment();
        final StructureAdjustmentDraft draft = state.draft().orElse(null);
        structureRoiSize.setValue(draft == null
                ? 100 : draft.thicknessPercent());
        structureBladeGap.setValue(draft == null
                ? 0 : draft.bladeGapPercent());
        structureRoiSizeValue.setText(structureRoiSize.getValue() + "%");
        structureBladeGapValue.setText(
                (structureBladeGap.getValue() > 0 ? "+" : "")
                        + structureBladeGap.getValue() + "%");
        final boolean active = manual && draft != null
                && draft.atlasSide() == activeWarpSide();
        final boolean anatomySelectionEnabled = manual && !state.active();
        guideSearch.setEnabled(anatomySelectionEnabled);
        otherGuideAcronym.setEnabled(anatomySelectionEnabled);
        selectOtherGuide.setEnabled(anatomySelectionEnabled);
        setupGuideSearch.setEnabled(anatomySelectionEnabled);
        if (setupAtlasBrowser != null) setupAtlasBrowser.setEnabled(anatomySelectionEnabled);
        setupOtherGuideQuery.setEnabled(anatomySelectionEnabled);
        selectSetupOtherGuide.setEnabled(anatomySelectionEnabled);
        structureRoiSize.setEnabled(active);
        structureBladeGap.setEnabled(active
                && draft.hasTwoPrincipalComponents());
        structureBladeGap.setToolTipText(draft != null
                && draft.hasTwoPrincipalComponents()
                ? "Move the two recognized blade groups equally apart or together without resizing them"
                : "Blade gap requires two recognized blade groups on the active atlas side");
        calculateStructureChanges.setEnabled(active && !state.loading());
        applyStructureChanges.setEnabled(active && !state.loading()
                && state.candidate().isPresent());
        useValidStructurePreview.setEnabled(active && !state.loading()
                && state.candidate().stream().anyMatch(candidate ->
                        !candidate.completesRequest()));
        resetHighlightedStructureUnit.setEnabled(active
                && state.highlightedUnitId().isPresent());
        cancelStructureChanges.setEnabled(manual && state.active());
        skipStructureStage.setEnabled(manual);
        updateExportPreviewAvailability(model, manual, draft, state);
        String message = state.message().orElse(active
                ? "Edit the requested shape, then Calculate structure preview."
                : "Create a 4–64 point editable ROI outline to begin.");
        if (active && state.candidate().isEmpty()) {
            message += " Preview exported ROI shows the currently installed "
                    + "magenta shape; the dashed cyan request is not exported.";
        }
        setWrappedLabelText(structureAdjustmentStatus,
                wrappedHtml(message));
        structureAdjustmentStatus.setToolTipText(message);
    }

    private void updateExportPreviewAvailability(
            final ReviewViewModel model,
            final boolean manual,
            final StructureAdjustmentDraft draft,
            final StructureAdjustmentViewState state) {
        final boolean calculatedPreviewMatches = draft != null
                && state.candidate().stream().anyMatch(candidate ->
                        candidate.draftHash().equals(draft.inputHash()));
        final boolean exportPreviewAvailable = manual
                && workflowStage == ReviewWorkflowStage.STRUCTURE
                && model.selectedAtlasRegion().isPresent();
        if (!exportPreviewAvailable && previewExportedRoi.isSelected()) {
            previewExportedRoi.setSelected(false);
            canvas.setExportedRoiPreviewVisible(false);
        }
        previewExportedRoi.setEnabled(exportPreviewAvailable);
        previewExportedRoi.setToolTipText(draft != null
                && !calculatedPreviewMatches
                ? "Show the installed magenta ROI bright; the dashed cyan "
                        + "request is not exported until it is calculated and applied"
                : "Show the installed or calculated ROI bright and the remaining tissue at 20% brightness");
    }

    private BoundaryFitAnchor selectedBoundaryFitAnchor() {
        if (latestModel == null || selectedBoundaryFitMatchId == null) {
            return null;
        }
        return latestModel.boundaryFit().draft().stream()
                .flatMap(draft -> draft.anchors().stream())
                .filter(anchor -> anchor.id().equals(
                        selectedBoundaryFitMatchId))
                .findFirst().orElse(null);
    }

    private void updateBoundaryFitSelectionButtons() {
        final BoundaryFitAnchor anchor = selectedBoundaryFitAnchor();
        final boolean enabled = anchor != null && latestModel != null
                && !latestModel.boundaryFit().loading();
        includeBoundaryFitMatch.setEnabled(enabled);
        removeBoundaryFitMatch.setEnabled(enabled
                && anchor.tissuePreviewPoint().isPresent());
        includeBoundaryFitMatch.setText(anchor != null && anchor.included()
                ? "Skip selected" : "Use selected");
        compactMeasured(includeBoundaryFitMatch);
    }

    private void updateBoundaryWarpSelectionButtons() {
        final java.util.List<BoundaryFitMatch> matches = latestModel == null ? java.util.List.of()
                : latestModel.boundaryWarp().drafts().stream().flatMap(request -> request.matches().stream())
                        .filter(match -> selectedBoundaryWarpMatchIds.contains(match.id())).toList();
        final boolean enabled = !matches.isEmpty() && !latestModel.boundaryWarp().loading();
        includeBoundaryWarpMatch.setEnabled(enabled && matches.stream().anyMatch(BoundaryFitMatch::included));
        restoreBoundaryWarpMatches.setEnabled(enabled && matches.stream().anyMatch(match -> !match.included()));
        removeBoundaryWarpMatch.setEnabled(enabled);
        final String count = matches.isEmpty() ? "No points selected"
                : matches.size() + (matches.size() == 1 ? " point selected" : " points selected");
        setWrappedLabelText(boundarySelectionCount, wrappedHtml(count
                + "<br>Click a dot; hold Shift, ⌘ or Ctrl to select more.", 260));
    }

    private void updateBoundaryFitPanelVisibility() {
        if (boundaryFitPanel == null) {
            return;
        }
        boundaryFitPanel.setVisible(transformTool.isSelected());
        boundaryFitPanel.revalidate();
        if (boundaryWarpPanel != null) {
            boundaryWarpPanel.setVisible(borderTool.isSelected());
            boundaryWarpPanel.revalidate();
        }
    }

    private void cancelBoundaryFitIfActive() {
        if (!updating && latestModel != null
                && latestModel.boundaryFit().active()) {
            controller.cancelBoundaryFit();
        }
        if (!updating && workflowStage == ReviewWorkflowStage.BORDER
                && latestModel != null
                && latestModel.boundaryWarp().active()) {
            controller.cancelBoundaryWarp();
        }
    }

    private static String displayStrategyText(
            final PreviewDisplayStrategy strategy) {
        return switch (strategy) {
            case PERCENTILE_0_5_TO_99_5 ->
                    "0.5th–99.5th percentile";
            case FINITE_MIN_MAX_FALLBACK ->
                    "finite min/max fallback";
        };
    }

    @Override
    public void reviewClosed() {
        manualRoiEditor.closeBackgroundTasks();
        canvas.dispose();
        calculationTimer.stop();
        planeSliderTimer.stop();
        guidedManualPanel = null;
        if (exportPanel != null) {
            exportPanel.close();
            exportPanel = null;
        }
        closeHandler.run();
    }

    private JComponent buildControls() {
        orientationDirect.setText("Direct");
        orientationReflected.setText("Reflected");
        activeAtlasLeft.setText("Atlas left");
        activeAtlasRight.setText("Atlas right");
        hemisphereLeft.setText("L");
        hemisphereRight.setText("R");
        hemisphereUnsure.setText("?");

        final JPanel setup = scrollableVerticalPanel();
        final JPanel tissueCropControls = section("Section outline",
                wrappedLabel("Keep the tissue you want to align. Leave debris outside; use Ignore damaged edge in Border for tears."),
                actionGrid(resuggestBoundary, editSectionOutline),
                compactRow(new JLabel("Drawing mode"), sectionOutlineMode),
                actionGrid(drawTissueCrop),
                actionGrid(finishTissueCrop, cancelTissueCropDraw, undoSectionOutline),
                tissueCropDrawStatus,
                wrappedLabel("The section outline guides alignment. Anatomical ROIs determine exported regions."));
        tissueCropControls.setName("tissueCropControls");
        tissueCropControls.add(WorkflowHelp.link(this, "outlining"));
        tissueCropControls.add(WorkflowHelp.firstUseHint("outlining", "Outline first: include tissue, leave debris outside. Your unfinished outline is kept when you change steps."));
        setup.add(tissueCropControls);
        setup.add(section("Place the atlas",
                compactRow(autoFitSection, cancelSetupFit, makeAtlasUpright), setupFitStatus,
                wrappedLabel("Auto-fit matches the cyan outline.", 260),
                precisionPlacementControls()));
        autoFitSection.setName("autoFitSection");
        autoFitSection.setToolTipText("Fit the current atlas plane to the cyan outline, or draw a section polygon below. AP, tilt and Direct/Reflected stay fixed. Undo restores the placement.");
        cancelSetupFit.setName("cancelSetupFit");
        makeAtlasUpright.setName("makeAtlasUpright");
        makeAtlasUpright.setToolTipText(
                "Remove rotation and skew while keeping the atlas centre and size. Use Atlas Undo to restore.");
        sectionMode.setToolTipText(
                "Full: both sides. Half: fit the detected image half, with optional supported remnant. Anatomical laterality remains separate. Disjoined: two independent atlas halves.");
        setup.add(section("Section and orientation",
                compactRow(new JLabel("Section"), sectionMode),
                compactRow(orientationDirect, orientationReflected),
                compactRow(new JLabel("Active atlas side"),
                        activeAtlasLeft, activeAtlasRight),
                compactRow(new JLabel("Visible side for Half"),
                        hemisphereLeft, hemisphereRight, hemisphereUnsure),
                halfFitSideSuggestion));
        halfFitSideSuggestion.setName("halfFitSideSuggestion");
        halfFitSideSuggestion.setVisible(false);
        setupAtlasBrowser = new AtlasGuideBrowser(controller.atlasHierarchy(),
                acronym -> selectTarget(acronym, false));
        setupAtlasBrowser.setName("setupAtlasGuideBrowser");
        setupPlaneOrigin.setName("setupPlaneOrigin");
        setupAtlasBrowser.setToolTipText(
                "Quick anatomy guide: search the Allen hierarchy by name or acronym.");
        levelSlider.setToolTipText("Choose the atlas slice along the front-to-back axis. Check internal structures as well as the outer outline.");
        sagittalTiltSlider.setToolTipText("Change the cutting angle across the atlas left-to-right direction. This selects an oblique atlas slice; it is separate from rotating the 2D overlay.");
        horizontalTiltSlider.setToolTipText("Change the cutting angle across the atlas top-to-bottom direction. This selects an oblique atlas slice; it is separate from rotating the 2D overlay.");
        leftRightTiltValue.setName("leftRightCuttingTilt"); topBottomTiltValue.setName("topBottomCuttingTilt");
        tiltLabel.setName("leftRightCuttingTiltLabel"); horizontalTiltLabel.setName("topBottomCuttingTiltLabel");
        leftRightTiltValue.setEditor(new JSpinner.NumberEditor(leftRightTiltValue, "0.0"));
        topBottomTiltValue.setEditor(new JSpinner.NumberEditor(topBottomTiltValue, "0.0"));
        leftRightTiltValue.setToolTipText("Left–right cutting tilt (legacy sagittal angle), in degrees. Selects an oblique atlas plane; source pixels stay fixed.");
        topBottomTiltValue.setToolTipText("Top–bottom cutting tilt (legacy horizontal angle), in degrees. Selects an oblique atlas plane; source pixels stay fixed.");
        cuttingPlaneHelp.setName("checkCuttingPlane"); returnToCci.setName("returnToCci"); returnToCci.setVisible(false);
        cuttingPlaneGuide = section("Compare intact anatomical landmarks",
                statusSection("1. Compare corpus callosum, hippocampus and anterior commissure. Look across both sides and from top to bottom.\n2. Adjust level and cutting tilt until the atlas landmarks agree. Image rotation is a separate placement tool.\n3. Return to CCI and record whether the sides are suitable for comparison. Angles alone cannot establish this."),
                actionGrid(button("Corpus callosum", () -> selectTarget("cc", false)),
                        button("Hippocampus", () -> selectTarget("HPF", false)),
                        button("Anterior commissure", () -> setupAtlasBrowser.searchFor("anterior commissure"))),
                cuttingPlaneDiagram,
                statusSection("DeepSlice can suggest the initial level and angles when opening a section. Inspect its estimate against intact anatomy; manual controls remain available. This does not correct tissue loss for tilt."),
                new JLabel("Compare intact structures on both sides before using a reflected reference."));
        cuttingPlaneGuide.setName("cuttingPlaneGuide"); cuttingPlaneGuide.setVisible(false);
        cuttingPlaneHelp.addActionListener(event -> { cuttingPlaneGuide.setVisible(cuttingPlaneHelp.isSelected()); revalidate(); });
        returnToCci.addActionListener(event -> {
            final Runnable action = cuttingPlaneReturn;
            cuttingPlaneReturn = null; returnToCci.setVisible(false); analysisReturnRail.setVisible(false);
            if (beforePlaneCheck != null) setWorkflowStage(beforePlaneCheck, false);
            if (action != null) action.run();
        });
        leftRightTiltValue.addChangeListener(event -> { if (!updating) controller.setSagittalTiltDegrees(((Number) leftRightTiltValue.getValue()).doubleValue()); });
        topBottomTiltValue.addChangeListener(event -> { if (!updating) controller.setHorizontalTiltDegrees(((Number) topBottomTiltValue.getValue()).doubleValue()); });
        setup.add(section("Atlas slice and cutting angle",
                setupPlaneOrigin,
                setupGuideSearch,
                setupAtlasBrowser,
                levelLabel, levelSlider,
                compactRow(tiltLabel, leftRightTiltValue), sagittalTiltSlider,
                compactRow(horizontalTiltLabel, topBottomTiltValue), horizontalTiltSlider,
                cuttingPlaneHelp, cuttingPlaneGuide,
                button("Reset to coronal plane",
                        controller::resetAtlasPlaneTilt)));
        final JPanel placement = scrollableVerticalPanel();
        placement.add(statusSection(
                "Choose a numbered amber atlas point on the right, then its matching cyan tissue-border point on the left."));
        boundaryFitPanel = section("Coarse boundary match",
                actionGrid(suggestBoundaryFit, skipBoundaryFitStage),
                actionGrid(restartBoundaryFit, applyBoundaryFit,
                        cancelBoundaryFit),
                boundaryFitSeparateAxes,
                actionGrid(includeBoundaryFitMatch,
                        removeBoundaryFitMatch),
                boundaryFitStatus);
        placement.add(boundaryFitPanel);

        final JPanel border = scrollableVerticalPanel();
        boundaryWarpPanel = section("Fit the atlas border",
                wrappedLabel(
                        "Check the automatic preview, adjust any dots, then apply. Deep internal atlas outlines stay fixed. Correct large placement errors in Outline &amp; plane first. Source pixels stay unchanged.<br><b>Green:</b> preview · <b>Orange:</b> applied atlas<br><b>Cyan:</b> section outline and target dots", 260),
                wrappedLabel("Full sections allow 2 preview pixels between dots. This also applies to automatic dots on a hand-edited half-section outline. Target dots stay exact.", 260),
                section("1. Check and apply",
                        suggestBoundaryWarpPairs,
                        wrappedLabel("Drag dots to correct the fit. Preview recalculates all sides; Apply keeps the result as one Atlas Undo step.", 260),
                        actionGrid(calculateBoundaryWarp, applyBoundaryWarp),
                        boundaryWarpLeftStatus, boundaryWarpRightStatus,
                        boundaryWarpStatus, stopBoundaryWarp, cancelBoundaryWarp),
                section("Automatic shortcut",
                        resuggestBoundaryWarpPairs,
                        wrappedLabel("Snap places untouched included dots on cyan and applies a valid complete result immediately. Usually it keeps manually placed targets and exclusions fixed. If a tiny midline correction would move a target, it stages the proposal for you to inspect and Apply.", 260)),
                section("Adjust the points",
                        new JLabel("Starting points per side"),
                        boundaryControlDensity,
                        wrappedLabel("24 per side means 48 total for a Full section. More points give finer manual control.", 260),
                        includeOppositeHalfRemnant,
                        resetBoundaryWarpRequestedMoves,
                        wrappedLabel("Reset returns targets to the applied atlas outline. The applied warp is kept.", 260),
                        boundarySelectionCount,
                        actionGrid(includeBoundaryWarpMatch, restoreBoundaryWarpMatches, removeBoundaryWarpMatch),
                        wrappedLabel("<b>Exclude:</b> keep the dot visible, but stop fitting it and the neighboring segments.<br><b>Include:</b> use the dot again. Segments need both end dots included.<br><b>Remove:</b> hide the dot and release its neighboring segments.", 260)),
                section("Continue without pending changes",
                        skipBoundaryWarpStage,
                        wrappedLabel("Discard pending edits and go to Interior. Your applied alignment is kept.", 260)),
                previousBorderDraft);
        border.add(boundaryWarpPanel);

        final JPanel interior = scrollableVerticalPanel();
        interior.add(section("Interior points",
                new JLabel("Dots per side"),
                interiorDotDensity,
                updateInteriorDots,
                addInteriorPoint,
                cancelInteriorCalculation,
                interiorDotStatus,
                interiorActionStatus,
                wrappedLabel(
                        "Drag either side's dots to adjust the interior. Add dot, then click inside a supported atlas side; its side is inferred from the click. Use Escape or Cancel add before placing it. Use Undo or Redo in the footer to revise an installed change."),
                applyInteriorStage,
                advancedInteriorDisclosure,
                advancedInteriorControls = verticalPanel()));
        applyInteriorStage.setVisible(false);
        cancelInteriorCalculation.setVisible(false);
        landmarkControls = landmarkForm();
        landmarkControls.setName("landmarkControls");
        landmarkControls.setVisible(false);
        landmarksMode = button("Landmarks", this::activateLandmarkMode);
        landmarksMode.setName("landmarksMode");
        localMode = button("Local points", this::activateLocalPointsMode);
        advancedInteriorDisclosure.setName("advancedInteriorDisclosure");
        advancedInteriorControls.setVisible(false);
        advancedInteriorControls.add(section("Point controls",
                pinInteriorPoint, releaseInteriorPoint));
        advancedInteriorControls.add(section("Other editing modes",
                compactRow(localMode, landmarksMode), landmarkControls));
        advancedInteriorDisclosure.addActionListener(event ->
                setAdvancedInteriorExpanded(
                        advancedInteriorDisclosure.isSelected()));

        final JPanel structure = scrollableVerticalPanel();
        batchRegionTargets.setVisible(false);
        structure.add(batchRegionTargets);
        structure.add(section("Atlas guide",
                wrappedLabel("Select one structure to display and copy"),
                guideSearch,
                roiAtlasBrowser = new AtlasGuideBrowser(controller.atlasHierarchy(),
                        acronym -> selectTarget(acronym, false))));
        structure.add(WorkflowHelp.link(this, "regions"));
        structure.add(WorkflowHelp.firstUseHint("regions", "Type a name or acronym, then choose a suggestion. Parent regions include their descendants."));
        setupGuideSearch.setVisible(false); guideSearch.setVisible(false);
        setupAtlasBrowser.setPreferenceChangeListener(() -> synchronizeBrowserPreferences(setupAtlasBrowser));
        roiAtlasBrowser.setPreferenceChangeListener(() -> synchronizeBrowserPreferences(roiAtlasBrowser));
        structure.add(manualRoiEditor);
        final JToggleButton legacyStructure = new JToggleButton(
                "Advanced Structure…");
        legacyStructure.setToolTipText(
                "Show legacy shared-warp Structure controls");
        final JPanel legacyStructurePanel = section(
                "Legacy shared-warp Structure",
                new JLabel("Outline vertices"),
                structureControlDensity,
                seedAtlasLeftHandles,
                clearSelectedStructure,
                compactRow(new JLabel("ROI thickness"),
                        structureRoiSizeValue),
                structureRoiSize,
                compactRow(new JLabel("Blade gap"),
                        structureBladeGapValue),
                structureBladeGap,
                calculateStructureChanges,
                actionGrid(applyStructureChanges,
                        useValidStructurePreview),
                resetHighlightedStructureUnit,
                actionGrid(cancelStructureChanges,
                        skipStructureStage),
                previewExportedRoi,
                structureAdjustmentStatus);
        legacyStructurePanel.setVisible(false);
        legacyStructure.addActionListener(event -> {
            legacyStructurePanel.setVisible(legacyStructure.isSelected());
            canvas.setManualWarpEditingEnabled(legacyStructure.isSelected());
            canvas.setStructureEditingEnabled(
                    legacyStructure.isSelected()
                            && workflowStage
                            == ReviewWorkflowStage.STRUCTURE);
            structure.revalidate();
            structure.repaint();
        });
        structure.add(legacyStructure);
        structure.add(legacyStructurePanel);

        final JPanel review = scrollableVerticalPanel();
        final JPanel advancedAtlasExport = section("Advanced atlas-projected export",
                refineManually, warnings, acceptance, errorStatus,
                button("Continue to atlas-region export…", this::acceptAndOpenExport));
        advancedAtlasExport.setName("advancedAtlasExportControls");
        advancedAtlasExport.setVisible(false);
        review.add(manualRoiEditor.compactReviewPanel(
                () -> setWorkflowStage(ReviewWorkflowStage.STRUCTURE),
                () -> {
                    advancedAtlasExport.setVisible(!advancedAtlasExport.isVisible());
                    review.revalidate(); review.repaint();
                }));
        review.add(advancedAtlasExport);

        suggestBoundaryFit.setToolTipText(
                "Start or resume numbered atlas matching; nearby tissue clicks snap to cyan and farther clicks stay exact");
        restartBoundaryFit.setToolTipText(
                "Discard the current numbered matches and start a fresh draft");
        skipBoundaryFitStage.setToolTipText(
                "Discard any Match draft, keep the installed Setup placement, and continue without a review revision");
        boundaryFitSeparateAxes.setToolTipText(
                "Allow independent positive width and height scaling; shear and reflection remain forbidden");
        includeBoundaryFitMatch.setToolTipText(
                "Skip or reuse the selected numbered atlas anchor");
        removeBoundaryFitMatch.setToolTipText(
                "Clear the selected tissue endpoint and match it again");
        suggestBoundaryWarpPairs.setToolTipText(
                "Prepare or resume editable border dots and a preview. Drag a dot to correct its target; Preview warp recalculates, then Apply warp commits the result.");
        resuggestBoundaryWarpPairs.setToolTipText(
                "Snap untouched included dots to cyan and apply a valid complete result as one Atlas Undo step. Usually it keeps manually placed targets and exclusions fixed. If a tiny midline-crossing correction would move a target, Snap stages the proposal for inspection and explicit Apply instead of applying it immediately. Fine cyan edge detail between dots is not chased.");
        resetBoundaryWarpRequestedMoves.setToolTipText(
                "Discard pending point moves and return dots to the current atlas border. The applied warp stays fixed.");
        skipBoundaryWarpStage.setToolTipText(
                "Discard any Border draft, keep the installed warp, and continue without a review revision");
        calculateBoundaryWarp.setToolTipText(
                "Recalculate a preview for every supported side using your current targets. This does not apply the warp.");
        skipInteriorStage.setToolTipText(
                "Discard only an unfinished Interior canvas gesture, keep every installed placement and warp, and continue without a review revision");
        interiorDotDensity.setToolTipText(
                "Number of regular interior dots to place on each supported anatomical side");
        updateInteriorDots.setToolTipText(
                "Replace the regular interior dots on both supported sides; user-placed dots remain");
        addInteriorPoint.setToolTipText(
                "Click once inside a supported atlas side to add a dot there. Side is inferred from the click; Escape or Cancel add cancels placement.");
        cancelInteriorCalculation.setToolTipText(
                "Stop the pending Interior calculation and keep the installed warp unchanged");
        applyInteriorStage.setToolTipText(
                "Continue to Draw ROIs. Interior drags are already applied and can be undone from the footer.");
        applyBoundaryWarp.setToolTipText(
                "Apply the complete valid preview for all supported sides together. Atlas Undo restores the previous alignment.");
        includeBoundaryWarpMatch.setToolTipText(
                "Keep selected dots visible, but stop fitting them and the outline segments on either side. Include selected points reverses this.");
        restoreBoundaryWarpMatches.setToolTipText(
                "Use the selected excluded dots in the next preview. A neighboring outline segment is fitted only when both its end dots are included.");
        removeBoundaryWarpMatch.setToolTipText(
                "Hide selected dots from this draft and release their neighboring outline segments. Automatic snapping preserves these exclusions.");
        boundaryControlDensity.setSelectedItem(24);
        interiorDotDensity.setSelectedItem(24);
        structureControlDensity.setSelectedItem(48);
        structureRoiSize.setMajorTickSpacing(50);
        structureRoiSize.setPaintTicks(true);
        structureRoiSize.setToolTipText(
                "Widen or narrow each local opposing-boundary pair from 75–300% around its fixed midpoint; this is not centre scaling");
        structureBladeGap.setMajorTickSpacing(25);
        structureBladeGap.setPaintTicks(true);
        structureBladeGap.setToolTipText(
                "Move the two recognized blades equally apart or together without changing their local thickness");
        calculateStructureChanges.setToolTipText(
                "Calculate one audited shared local-warp preview after all requested edits");
        applyStructureChanges.setToolTipText(
                "Install the calculated valid preview as one Undo revision");
        useValidStructurePreview.setToolTipText(
                "Replace the requested shape with the calculated valid positions without creating a revision");
        resetHighlightedStructureUnit.setToolTipText(
                "Reset only the locally limiting pair or unpaired dot to its amber starts");
        skipStructureStage.setToolTipText(
                "Discard the transient Structure request, keep installed geometry, and continue without a revision");
        updateBoundaryWarpButtonLabel();
        interiorDotDensity.setName("gridControlDensity");
        updateInteriorDots.setName("setInteriorGridControls");
        boundaryControlDensity.setName("boundaryControlDensity");
        structureControlDensity.setName("structureControlDensity");
        structureRoiSize.setName("structureRoiSize");
        structureBladeGap.setName("structureBladeGap");
        calculateStructureChanges.setName(
                "calculateStructureAdjustmentPreview");
        applyStructureChanges.setName("applyStructureChanges");
        useValidStructurePreview.setName("useValidStructurePreviewAsDraft");
        resetHighlightedStructureUnit.setName(
                "resetHighlightedStructureUnit");
        cancelStructureChanges.setName("cancelStructureChanges");
        skipStructureStage.setName("skipStructureStage");
        previewExportedRoi.setName("previewExportedRoi");
        activeAtlasLeft.setName("activeAtlasLeft");
        activeAtlasRight.setName("activeAtlasRight");
        resuggestBoundary.setName("resuggestBoundary");
        drawTissueCrop.setName("drawTissueCropPolygon");
        finishTissueCrop.setName("finishTissueCropPolygon");
        cancelTissueCropDraw.setName("cancelTissueCropPolygon");
        drawTissueCrop.setToolTipText(
                "Click tissue-border points to draw a replacement cyan crop polygon");
        finishTissueCrop.setToolTipText(
                "Close and install the reviewer-drawn crop polygon");
        cancelTissueCropDraw.setToolTipText(
                "Discard the unfinished polygon without changing review state");
        suggestBoundaryFit.setName("suggestBoundaryFit");
        restartBoundaryFit.setName("restartBoundaryFit");
        skipBoundaryFitStage.setName("skipBoundaryFitStage");
        boundaryFitSeparateAxes.setName("boundaryFitSeparateAxes");
        applyBoundaryFit.setName("applyBoundaryFit");
        cancelBoundaryFit.setName("cancelBoundaryFit");
        includeBoundaryFitMatch.setName("toggleSelectedBoundaryFitMatch");
        suggestBoundaryWarpPairs.setName("suggestBoundaryWarpPairs");
        resuggestBoundaryWarpPairs.setName("resuggestBoundaryWarpPairs");
        resetBoundaryWarpRequestedMoves.setName("resetBoundaryWarpRequestedMoves");
        skipBoundaryWarpStage.setName("skipBoundaryWarpStage");
        skipInteriorStage.setName("skipInteriorStage");
        calculateBoundaryWarp.setName("calculateBoundaryWarpPreview");
        applyBoundaryWarp.setName("applyBoundaryWarp");
        boundaryWarpStatus.setName("boundaryWarpStatus");
        boundaryWarpLeftStatus.setName("boundaryWarpLeftStatus");
        boundaryWarpRightStatus.setName("boundaryWarpRightStatus");
        cancelBoundaryWarp.setName("cancelBoundaryWarp");
        stopBoundaryWarp.setName("stopBoundaryWarp");
        includeBoundaryWarpMatch.setName("toggleSelectedBoundaryWarpMatch");
        restoreBoundaryWarpMatches.setName("includeSelectedBoundaryWarpMatches");
        removeBoundaryWarpMatch.setName("deleteSelectedBoundaryWarpMatches");
        boundarySelectionCount.setName("boundarySelectionCount");
        includeOppositeHalfRemnant.setName(
                "includeOppositeHalfRemnant");
        seedAtlasLeftHandles.setName("setStructureControls");
        clearSelectedStructure.setName("clearSelectedStructureControls");
        clearLocalWarp.setName("clearInternalWarp");
        fitLandmarks.setName("fitLandmarksSimilarity");
        fitLandmarksAffine.setName("fitLandmarksAffine");
        fitLandmarksLocalWarp.setName("fitLandmarksLocalWarp");
        addInteriorPoint.setName("addInteriorPoint");
        cancelInteriorCalculation.setName("cancelInteriorCalculation");
        pinInteriorPoint.setName("pinInteriorPoint");
        releaseInteriorPoint.setName("releaseInteriorPoint");
        interiorDotStatus.setName("interiorDotStatus");
        interiorActionStatus.setName("interiorActionStatus");
        pinInteriorPoint.setToolTipText(
                "Keep the selected Interior point at its current position during other edits");
        releaseInteriorPoint.setToolTipText(
                "Let the selected Interior point move with the deformation; current shape stays fixed until the next edit");
        sectionMode.setName("reviewSectionMode");
        tissueClipping.setName("displayTissueClipping");
        tissueClipping.setToolTipText(
                "Limit atlas guides and atlas-region exports to the cyan tissue boundary. "
                + "Turn off if detection misses tissue. Alignment and drawn ROIs stay fixed; Atlas Undo restores this setting.");
        editTissueCrop.setName("editTissueCrop");
        showDisplacementLines.setName("displayDisplacementLines");
        guideThickness.setName("displayGuideThickness");
        stageInspector.setName("progressiveAlignmentInspector");
        final JScrollPane setupScroll = verticalScroll(setup);
        setupScroll.setName("manualInspectorScroll");
        stageInspector.add(setupScroll, "0");
        stageInspector.add(namedVerticalScroll(placement,
                "workflowStage1Scroll"), "1");
        stageInspector.add(namedVerticalScroll(border,
                "workflowStage2Scroll"), "2");
        stageInspector.add(namedVerticalScroll(interior,
                "workflowStage3Scroll"), "3");
        final JPanel roiWorkspace = new JPanel(new BorderLayout(0, 4));
        roiWorkspace.setName("manualRoiWorkspace");
        roiWorkspace.add(manualRoiEditor.fixedSelectionControls(), BorderLayout.NORTH);
        roiWorkspace.add(namedVerticalScroll(structure,
                "workflowStage4Scroll"), BorderLayout.CENTER);
        stageInspector.add(roiWorkspace, "4");
        stageInspector.add(namedVerticalScroll(review,
                "workflowStage5Scroll"), "5");
        stageInspectorCards.show(stageInspector, "0");
        manualPanel = stageInspector;
        landmarkPanel = stageInspector;
        buildViewPopup();
        return stageInspector;
    }

    private JPanel canvasHost() {
        final JPanel host = new JPanel(new BorderLayout(0, 4));
        canvasToolbar = new JPanel();
        // Unlike BoxLayout, recompute width-dependent row heights on each resize.
        canvasToolbar.setLayout(new java.awt.LayoutManager() {
            public void addLayoutComponent(final String name, final Component child) { }
            public void removeLayoutComponent(final Component child) { }
            public Dimension preferredLayoutSize(final java.awt.Container parent) {
                int width = 0;
                int height = 0;
                for (final Component child : parent.getComponents()) {
                    if (child.isVisible()) {
                        final Dimension size = child.getPreferredSize();
                        width = Math.max(width, size.width);
                        height += size.height;
                    }
                }
                return new Dimension(width, height);
            }
            public Dimension minimumLayoutSize(final java.awt.Container parent) {
                return preferredLayoutSize(parent);
            }
            public void layoutContainer(final java.awt.Container parent) {
                int y = 0;
                for (final Component child : parent.getComponents()) {
                    if (child.isVisible()) {
                        final int height = child.getPreferredSize().height;
                        child.setBounds(0, y, parent.getWidth(), height);
                        y += height;
                    }
                }
            }
        });
        canvasToolbar.setName("compactToolbarStack");
        canvasToolbar.setToolTipText(
                "Mouse wheel zooms the pane under the cursor; Space-drag pans.");
        interactionToolbar = compactToolbarRow();
        interactionToolbar.setName("interactionToolbarRow");
        panTool.setName("temporaryPanTool");
        panTool.setToolTipText(
                "Pan the current view; click again to return to the active alignment tool");
        transformTool.setName("placementTransformTool");
        borderTool.setName("outerBoundaryWarpTool");
        pointsTool.setName("localWarpPointsTool");
        transformTool.setToolTipText(
                "Drag corners or side handles to resize; hold Shift to keep proportions; clear local warp before returning");
        pointsTool.setToolTipText(
                "Start local refinement and install 24 grid points per supported atlas side");
        borderTool.setToolTipText(
                "Pair the atlas exterior to the cyan tissue border by clicking or dragging endpoints");
        final JPanel workflowRail = compactToolbarRow();
        workflowRail.setName("simpleWorkflowRail");
        workflowRail.add(new JLabel("Open ✓  →"));
        alignWorkflowButton.setName("alignWorkflow");
        alignWorkflowButton.addActionListener(event -> setWorkflowStage(ReviewWorkflowStage.SETUP_AND_PLANE));
        workflowRail.add(compactMeasured(alignWorkflowButton));
        workflowRail.add(new JLabel("→"));
        alignStepRail.setName("alignmentStepRail");
        for (int index = 0; index < workflowStepButtons.length; index++) {
            final JButton step = workflowStepButtons[index];
            step.setName("workflowStep" + index);
            step.setMargin(new Insets(3, 7, 3, 7));
            compactMeasured(step);
            if (index <= ReviewWorkflowStage.INTERIOR.index()) alignStepRail.add(step);
            else {
                workflowRail.add(step);
                if (index == ReviewWorkflowStage.STRUCTURE.index()) workflowRail.add(new JLabel("→"));
            }
            if (index == ReviewWorkflowStage.MATCH.index()) step.setVisible(false);
        }
        canvasToolbar.add(workflowRail);
        sectionNavigation.setName("batchSectionNavigation");
        sectionNavigation.setVisible(false);
        canvasToolbar.add(sectionNavigation);
        analysisReturnRail.setName("analysisReturnRail");
        analysisReturnRail.add(returnToCci);
        analysisReturnRail.setVisible(false);
        canvasToolbar.add(analysisReturnRail);
        canvasToolbar.add(alignStepRail);
        interactionToolbar.add(displayOnly(compactMeasured(panTool), "temporaryPanTool"));
        interactionToolbar.add(displayOnly(compactMeasured(button("Zoom −", canvas::zoomTissueOut)), "viewportZoomOut"));
        interactionToolbar.add(displayOnly(compactMeasured(button("Fit", this::fitCurrentWorkflowView)), "viewportFit"));
        interactionToolbar.add(displayOnly(compactMeasured(button("Zoom +", canvas::zoomTissueIn)), "viewportZoomIn"));
        final JPanel opacity = new JPanel(new BorderLayout(2, 0));
        opacity.setPreferredSize(new Dimension(132, 30));
        opacity.add(new JLabel("Overlay"), BorderLayout.WEST);
        opacity.add(overlayOpacity, BorderLayout.CENTER);
        interactionToolbar.add(displayOnly(opacity, "viewportOpacity"));
        interactionToolbar.add(compactWidth(tissueClipping,
                tissueClipping.getPreferredSize().width));
        compactMeasured(viewOptions);
        interactionToolbar.add(viewOptions);
        workflowGuide.setName("workflowGuide");
        workflowGuide.setToolTipText(
                "Open a step-by-step guide for the fast review workflow");
        interactionToolbar.add(displayOnly(compactMeasured(workflowGuide), "workflowGuide"));
        canvasToolbar.add(interactionToolbar);
        final JPanel inspectionRow = compactToolbarRow();
        inspectionRow.setName("pointSelectionAndInspector");
        selectDotsTool.setName("selectDotsTool");
        selectDotsTool.setToolTipText("Drag a rectangle around dots; Shift / Command adds. Drag a selected dot to move the group. Escape clears.");
        inspectRegionsTool.setName("inspectRegionsTool");
        inspectRegionsTool.setToolTipText("Hover for an atlas region name. Click to keep its guide; Clear guide removes it. This does not edit your ROIs.");
        selectDotsTool.addActionListener(event -> {
            if (selectDotsTool.isSelected()) {
                inspectRegionsTool.setSelected(false); canvas.setRegionInspectionEnabled(false);
                panTool.setSelected(false); restoreCanvasStageTool();
            }
            canvas.setBoxSelectionEnabled(selectDotsTool.isSelected());
        });
        inspectRegionsTool.addActionListener(event -> {
            if (inspectRegionsTool.isSelected()) {
                selectDotsTool.setSelected(false); canvas.setBoxSelectionEnabled(false);
                panTool.setSelected(false); restoreCanvasStageTool();
            }
            canvas.setRegionInspectionEnabled(inspectRegionsTool.isSelected());
        });
        inspectionRow.add(compactMeasured(selectDotsTool));
        inspectionRow.add(displayOnly(compactMeasured(inspectRegionsTool), "inspectRegionsTool"));
        clearGuide.setName("clearAtlasGuide");
        clearGuide.setToolTipText("Remove the selected atlas guide. Your drawn ROIs, alignment and export choices stay unchanged.");
        clearGuide.addActionListener(event -> runCanvasEdit("Guide not cleared", controller::clearSelectedAtlasRegion));
        inspectionRow.add(displayOnly(compactMeasured(clearGuide), "clearAtlasGuide"));
        final JLabel gestureHelp = new JLabel("Hover: name · Click: keep guide");
        gestureHelp.setFont(gestureHelp.getFont().deriveFont(11f)); inspectionRow.add(gestureHelp);
        canvasToolbar.add(inspectionRow);
        calculationBar.setName("calculationProgress"); calculationBar.setStringPainted(true);
        calculationBar.setPreferredSize(new Dimension(210, 22));
        calculationBar.setToolTipText("How much calculation work is complete. This does not measure anatomical accuracy or predict the time remaining.");
        calculationDetail.setName("calculationProgressDetail");
        calculationRow.add(calculationBar, BorderLayout.WEST);
        calculationRow.add(calculationDetail, BorderLayout.CENTER);
        cancelCalculation.setName("cancelCalculation");
        cancelCalculation.setToolTipText("Stop this calculation. Keep the previous alignment and your requested points.");
        cancelCalculation.addActionListener(event -> {
            if (controller.manualWarpCalculationRunning()) controller.cancelManualWarpCalculation();
            else if (controller.boundaryWarpState().loading()) controller.stopBoundaryWarpCalculation();
        });
        calculationRow.add(cancelCalculation, BorderLayout.EAST);
        calculationRow.setBorder(javax.swing.BorderFactory.createEmptyBorder(2, 6, 4, 6));
        calculationRow.setVisible(false); canvasToolbar.add(calculationRow);
        canvasToolbar.add(workflowNotice);
        orientationDirect.setToolTipText(
                "Atlas left appears on image left (default)");
        orientationReflected.setToolTipText(
                "Atlas left appears on image right");
        hemisphereLeft.setToolTipText("Visible anatomical left hemisphere");
        hemisphereRight.setToolTipText("Visible anatomical right hemisphere");
        hemisphereUnsure.setToolTipText("Visible laterality is unsure");
        final JPanel persistent = compactToolbarRow();
        persistent.setName("persistentToolbarRow");
        toolbarUndo.setName("persistentUndo");
        toolbarRedo.setName("persistentRedo");
        toolbarReset.setName("persistentReset");
        toolbarClearWarp.setName("persistentClearWarp");
        toolbarBack.setName("persistentBack");
        toolbarNext.setName("persistentNext");
        toolbarSkip.setName("persistentStageSkip");
        toolbarAccept.setName("persistentAccept");
        showPointLabels.setName("displayPointLabels");
        showDeformationGrid.setName("displayWarpGrid");
        overlayOpacity.setName("displayOverlayOpacity");
        allSections.setName("batchAllSections");
        allSections.setToolTipText("Return to the section list. This review stays open with its current alignment and Undo history.");
        allSections.setVisible(false);
        allSections.addActionListener(event -> {
            if (returnToSectionsAction != null) returnToSectionsAction.run();
        });
        persistent.add(displayOnly(compactMeasured(allSections), "batchAllSections"));
        persistent.add(compactMeasured(toolbarBack));
        toolbarNext.setVisible(false);
        persistent.add(toolbarNext);

        stagePrimary.setName("persistentStagePrimary");
        stagePrimary.addActionListener(event -> stagePrimaryAction());
        persistent.add(compactMeasured(stagePrimary));

        persistent.add(compactMeasured(toolbarUndo));
        persistent.add(compactMeasured(toolbarRedo));
        final JButton advancedActions = new JButton("Advanced ▾");
        advancedActions.setName("advancedAlignmentActions");
        final javax.swing.JPopupMenu advancedMenu = new javax.swing.JPopupMenu();
        final java.util.List<JButton> advancedButtons = java.util.List.of(toolbarReset, toolbarAccept, toolbarClearWarp, toolbarSkip);
        for (final JButton action : advancedButtons) {
            action.setVisible(false); persistent.add(action);
            final javax.swing.JMenuItem item = new javax.swing.JMenuItem(action.getText());
            item.addActionListener(event -> action.doClick()); advancedMenu.add(item);
        }
        advancedActions.setComponentPopupMenu(advancedMenu);
        advancedActions.addActionListener(event -> {
            for (int i = 0; i < advancedButtons.size(); i++) {
                final var source = advancedButtons.get(i);
                final var item = (javax.swing.JMenuItem) advancedMenu.getComponent(i);
                item.setEnabled(source.isEnabled()); item.setText(source.getText()); item.setToolTipText(source.getToolTipText());
            }
            advancedMenu.show(advancedActions, 0, advancedActions.getHeight());
        });
        // Keep the existing controls as the single action endpoints; only their placement changes.
        persistent.add(compactMeasured(advancedActions));
        final JPanel states = compactToolbarRow();
        reviewStates.setName("separateReviewStates"); states.add(reviewStates);
        fixedFooter.add(states, BorderLayout.NORTH); fixedFooter.add(persistent, BorderLayout.CENTER);
        add(fixedFooter, BorderLayout.SOUTH);
        manualRegionToolbar.setName("manualRegionToolbar");
        manualRegionToolbar.add(new JLabel("Manual region overlay"));
        manualRegionToolbar.add(button("Zoom −", canvas::zoomTissueOut));
        manualRegionToolbar.add(button("Fit image", canvas::fitTissueView));
        manualRegionToolbar.add(button("Zoom +", canvas::zoomTissueIn));
        manualRegionToolbar.setVisible(false);
        final JPanel toolbars = new JPanel(new BorderLayout());
        toolbars.add(manualRegionToolbar, BorderLayout.NORTH);
        toolbars.add(canvasToolbar, BorderLayout.CENTER);
        host.add(toolbars, BorderLayout.NORTH);
        host.add(canvas, BorderLayout.CENTER);
        compactStatus.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        compactStatus.setPreferredSize(new Dimension(100, 24));
        final JPanel footer = new JPanel(new BorderLayout(6, 0));
        footer.add(compactStatus, BorderLayout.CENTER);
        footer.add(org.atlasalign.plugin.ui.PluginBranding.creditLabel(), BorderLayout.EAST);
        overlayLegend.setName("overlayLegend"); overlayLegend.setFont(overlayLegend.getFont().deriveFont(10f));
        overlayLegend.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        canvasFooter.add(overlayLegend, BorderLayout.NORTH); canvasFooter.add(footer, BorderLayout.SOUTH);
        host.add(canvasFooter, BorderLayout.SOUTH);
        return host;
    }

    /** Batch navigation keeps this live review and its Undo history intact. */
    public void setReturnToSectionsAction(final Runnable action) {
        returnToSectionsAction = java.util.Objects.requireNonNull(action);
        allSections.setVisible(true);
        revalidate();
        repaint();
    }

    /** Section navigation never initializes or clears the review being left. */
    public void setSectionNavigationContext(final int ordinal, final int total,
            final Runnable previous, final Runnable next, final Runnable returnToSlide) {
        if (ordinal < 1 || ordinal > total) throw new IllegalArgumentException("Invalid section position");
        sectionNavigation.removeAll();
        sectionNavigation.add(new JLabel("Section " + ordinal + " of " + total));
        final JButton prior = new JButton("Previous section");
        prior.setName("previousSection"); prior.setEnabled(previous != null);
        prior.addActionListener(event -> { if (previous != null) previous.run(); });
        final JButton following = new JButton("Next section");
        following.setName("nextSection"); following.setEnabled(next != null);
        following.addActionListener(event -> { if (next != null) next.run(); });
        final JButton overview = new JButton("Return to slide");
        overview.setName("returnToSlide");
        overview.addActionListener(event -> returnToSlide.run());
        sectionNavigation.add(prior); sectionNavigation.add(following); sectionNavigation.add(overview);
        returnToSectionsAction = Objects.requireNonNull(returnToSlide);
        allSections.setVisible(false); sectionNavigation.setVisible(true); revalidate(); repaint();
    }

    /** A batch preset suggests guides; it never copies another section's geometry. */
    public void setBatchRegionTargets(final java.util.List<String> acronyms) {
        final var verified = controller.atlasHierarchy().stream().map(region -> region.acronym())
                .collect(java.util.stream.Collectors.toSet());
        final var targets = acronyms.stream().filter(verified::contains).distinct().toList();
        batchRegionTargets.removeAll(); batchRegionTargets.setVisible(!targets.isEmpty());
        if (!targets.isEmpty()) {
            final JComboBox<String> chooser = new JComboBox<>();
            chooser.setName("batchPresetRegions"); chooser.addItem("Choose a preset region…");
            targets.forEach(chooser::addItem);
            chooser.addActionListener(event -> {
                if (chooser.getSelectedIndex() > 0) selectTarget((String) chooser.getSelectedItem(), false);
            });
            batchRegionTargets.add(new JLabel("Preset regions"), BorderLayout.NORTH);
            batchRegionTargets.add(chooser, BorderLayout.CENTER);
        }
        revalidate(); repaint();
    }

    private void buildViewPopup() {
        viewPopup.setName("reviewViewPopup");
        viewOptions.setComponentPopupMenu(viewPopup);
        viewPopup.add(advancedMatch);
        viewPopup.addSeparator();
        viewPopup.add(showBefore);
        viewPopup.add(showAfter);
        viewPopup.add(showCompare);
        viewPopup.addSeparator();
        viewPopup.add(editTissueCrop);
        showAtlasBoundaries.setName("displayAtlasBoundaries");
        showAtlasBoundaries.setToolTipText("Show or hide the grey atlas boundaries on the tissue image for this window. Guides, drawn ROIs and exports are unchanged.");
        showAtlasBoundaries.addActionListener(event -> canvas.setAtlasBoundariesVisible(showAtlasBoundaries.isSelected()));
        viewPopup.add(showAtlasBoundaries);
        viewPopup.add(outerBoundaries);
        outerBoundaries.addActionListener(event -> canvas.setOuterBoundariesOnly(outerBoundaries.isSelected()));
        viewPopup.add(showDeformationGrid);
        viewPopup.add(showPointLabels);
        viewPopup.add(showDisplacementLines);
        viewPopup.addSeparator();
        viewPopup.add(selectedGuideColor);
        viewPopup.add(dimGuideColor);
        final JPanel thickness = new JPanel(new BorderLayout(4, 0));
        thickness.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        thickness.add(new JLabel("ROI thickness"), BorderLayout.WEST);
        thickness.add(guideThickness, BorderLayout.CENTER);
        viewPopup.add(thickness);
        advancedMatch.addActionListener(event ->
                setWorkflowStage(ReviewWorkflowStage.MATCH));
    }

    private void showWorkflowGuide() {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        final JTextArea steps = new JTextArea(workflowGuideText());
        steps.setEditable(false);
        steps.setLineWrap(true);
        steps.setWrapStyleWord(true);
        steps.setCaretPosition(0);
        steps.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        final JScrollPane scroll = new JScrollPane(steps);
        scroll.setPreferredSize(new Dimension(560, 500));
        scroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        JOptionPane.showMessageDialog(this,
                org.atlasalign.plugin.ui.PluginBranding.withCredit(scroll),
                "AtlasAlign Lite — step-by-step guide",
                JOptionPane.INFORMATION_MESSAGE);
    }

    static String workflowGuideText() {
        return """
                FAST REVIEW WORKFLOW

                0. Setup & Plane
                Choose Full, Half, or Disjoined; confirm orientation and side; then use the AP slider or Page Up/Page Down to find the best atlas plane. Auto-fit to section moves, rotates, stretches and skews the atlas to the cyan section outline while keeping AP, tilt and reflection fixed. If no outline exists, draw a section polygon. Plane and outline changes refit automatically until you move, rotate or scale the atlas manually. Press Auto-fit to enable automatic fitting again. Opening a saved project preserves its placement. After a warp is applied, Undo or clear it before global refitting. Canvas arrows nudge by 1 source pixel; Shift-arrows use 10.

                1. Border (optional)
                Entering Border fits the whole section in view, distributes points along the complete exterior including the lower rim, places targets on cyan and calculates a preview for every supported side. Inspect the green result, then choose Apply warp. Edit border points prepares or resumes the editable dots. Drag targets to correct the fit: nearby drops snap to cyan and farther drops stay exact. Editing either side makes the combined preview outdated; Preview warp recalculates every supported side before Apply becomes available. No partial movement is installed. Full sections allow up to 2 preview pixels of curve tolerance between dots for a practical border fit; target dots in the proposed result and fold checks stay exact, and near-seam corrections appear in Preview. Automatic dots on a hand-edited half-section outline also allow 2 preview pixels between dots. Moving a half-section target by hand selects precise interpolation. Reset pending point moves returns targets to the current atlas without removing the applied warp. Snap & apply now places untouched included dots on cyan and applies a valid complete result as one Atlas Undo step. It usually keeps manually placed targets and exclusions fixed. If a tiny midline-crossing correction would move a target, Snap stages the proposal so you can inspect and Apply it instead of applying immediately. Excluded and removed points stay out of the fit. Cancel calculation stops a running calculation and keeps the points. Discard border draft removes pending points and the preview. Both keep the applied alignment. Exclude keeps a dot visible but releases it and the outline segments on either side; Include uses it again; Remove hides it and releases those segments. A segment is fitted only when both end dots are included. Skip changes & continue discards pending point edits and moves to Interior. Border calculations can take several minutes on detailed tissue outlines.

                2. Interior (optional)
                Add distributed interior points only when internal anatomy needs local adjustment. Drag either side's dots to adjust them; the complete exterior stays fixed. Each completed edit is checked asynchronously. The installed warp stays active while it calculates; Cancel calculation stops that request and keeps the previous installed geometry. To add one dot, click Add dot and click inside the atlas side where it belongs. The side is inferred from that location. A click on a seam, gap, border or unsupported area is rejected without adding a dot. Press Escape or click Cancel add before placement to disarm it. Each completed drag reaches the assigned position or stays unapplied with a yellow requested-position marker. Previously positioned points stay anchored; untouched grid points move with the deformation. Select a point and use Pin selected point to hold it, or Release selected point to let it move with later edits. Filled dots mean anchored; open rings mean free. The accepted Border remains fixed. Continue to ROIs keeps the current result and hides the points; return to Interior to edit again. Atlas Undo reverses a completed edit. Skip when no adjustment is needed.

                3. Draw ROIs
                Choose an Atlas guide from the dropdown, or type a name/acronym to filter the Allen hierarchy and select a result. Use Auto and Create from guide to begin. Drag cyan points to refine the ROI. Shift-click an edge adds a point; right-click a point removes it. Shift-click or Command-click rows to select several ROIs, then Delete selected. ROI Undo restores the deletion. More drawing tools includes freehand drawing, separate pieces and Exclude area inside ROI: draw around a tear or empty space to leave it out of the export without erasing source pixels.

                4. Review & Export
                Turn on Preview export mask: selected ROIs stay bright and everything else is shown at 20%. Finished means a closed outline, not verified anatomy. Check each polygon against the tissue, then export. Every source pixel whose centre is inside an included polygon and outside its holes is exported.

                MULTIPLE SECTIONS ON A SLIDE
                Open the slide in Fiji. Draw one rectangle around each section and add each to ROI Manager (T). Use Plugins → AtlasAlign Lite → Batch / Whole-Slide Review and choose the ROI Manager markers option. All ROI Manager markers are included by default; Selected markers only is an explicit option. Each row becomes an independent review with its own atlas level and ROIs. Click All sections in any review to return to the queue; opening that row again returns to its live window with the same alignment and Undo history. The project folder keeps the queue and ROI drafts; source pixels remain unchanged. Markers select whole sections, not anatomical regions. A downloaded example may include a section_markers.zip to load in ROI Manager → More → Open.

                ADVANCED MATCH
                Open View ▾ → Advanced: numbered Match anchors only when Setup needs extra coarse-placement anchors. Normal Next navigation intentionally bypasses this stage.

                IMPORTANT
                Keyboard shortcuts: Cmd/Ctrl+Z undoes and Cmd/Ctrl+Shift+Z redoes. In Draw ROIs they operate the independent ROI history; in every other review stage they operate atlas alignment history. Editable text fields keep their normal text undo/redo. Atlas lines are guides. Once copied, an editable polygon is the export mask and remains fixed when the plane or alignment changes. Atlas Accept/Undo/Redo apply to alignment only; ROI Undo/Redo apply to polygons. Export uses untouched original source pixels.
                """;
    }

    private void fitCurrentWorkflowView() {
        if (workflowStage == ReviewWorkflowStage.MATCH) {
            canvas.fitBothViews();
        } else {
            canvas.fitTissueView();
        }
    }

    private void loadDisplayPreferences() {
        final Color selected = new Color(preferences.getInt(
                "selected-guide-color",
                ReviewCanvas.SELECTED_REGION_COLOR.getRGB()), true);
        final Color dim = new Color(preferences.getInt(
                "dim-guide-color", ReviewCanvas.DIM_REGION_COLOR.getRGB()),
                true);
        final double requestedThickness = preferences.getDouble(
                "guide-thickness", 1.25);
        final double thickness = Math.max(0.5,
                Math.min(5.0, requestedThickness));
        guideThickness.setValue(thickness);
        selectedGuideColor.setBackground(selected);
        dimGuideColor.setBackground(dim);
        selectedGuideColor.setOpaque(true);
        dimGuideColor.setOpaque(true);
        canvas.setRegionStyle(selected, dim, thickness);
        canvas.setDisplacementLinesVisible(true);
    }

    private void chooseGuideColor(final boolean selected) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        final Color initial = selected ? canvas.selectedRegionColor()
                : canvas.dimRegionColor();
        final Color chosen = JColorChooser.showDialog(this,
                selected ? "Selected ROI color" : "Dim guide color",
                initial);
        if (chosen == null) {
            return;
        }
        final Color selectedColor = selected ? chosen
                : canvas.selectedRegionColor();
        final Color dimColor = selected ? canvas.dimRegionColor() : chosen;
        selectedGuideColor.setBackground(selectedColor);
        dimGuideColor.setBackground(dimColor);
        preferences.putInt("selected-guide-color", selectedColor.getRGB());
        preferences.putInt("dim-guide-color", dimColor.getRGB());
        canvas.setRegionStyle(selectedColor, dimColor,
                ((Number) guideThickness.getValue()).doubleValue());
    }

    private JPanel precisionPlacementControls() {
        precisionControls.setName("precisionPlacementControls");
        precisionControls.setLayout(new BoxLayout(precisionControls, BoxLayout.Y_AXIS));
        precisionControls.setAlignmentX(Component.LEFT_ALIGNMENT);
        final JPanel tools = compactRow();
        for (final ReviewCanvas.PlacementTool tool : ReviewCanvas.PlacementTool.values()) {
            if (tool == ReviewCanvas.PlacementTool.ALL) continue;
            final String label = tool.name().substring(0, 1) + tool.name().substring(1).toLowerCase(java.util.Locale.ROOT);
            final JButton choice = button(label, () -> {
                canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM); canvas.setPlacementTool(tool); panTool.setSelected(false);
                compactStatus.setText(label + " mode · arrow keys nudge 1 source pixel; Shift = 10");
            });
            choice.setName("placement" + label); tools.add(choice);
        }
        precisionControls.add(tools);
        lockAspectRatio.setName("lockAtlasProportions"); lockAspectRatio.addActionListener(event -> canvas.setAspectRatioLocked(lockAspectRatio.isSelected()));
        precisionControls.add(lockAspectRatio);
        final JPanel numbers = new JPanel(new java.awt.GridLayout(0, 1, 0, 4)) {
            @Override public Dimension getMinimumSize() { return new Dimension(0, getPreferredSize().height); }
        };
        numbers.setName("numericPlacementFields"); numbers.setAlignmentX(Component.LEFT_ALIGNMENT);
        numbers.setVisible(false);
        final JToggleButton numeric = new JToggleButton("Numeric adjustments…");
        numeric.setName("showNumericAdjustments");
        numeric.addActionListener(event -> {
            numbers.setVisible(numeric.isSelected());
            for (java.awt.Container parent = numbers; parent != null; parent = parent.getParent()) parent.invalidate();
            revalidate();
            repaint();
        });
        precisionControls.add(numeric);
        final JSpinner dx = precisionNumber(0, -1000000, 1000000, 1, "moveSourceX");
        final JSpinner dy = precisionNumber(0, -1000000, 1000000, 1, "moveSourceY");
        numbers.add(precisionRow("Δ X/Y px", dx, dy, button("Move", () -> numericEdit(() -> {
            dx.commitEdit(); dy.commitEdit(); canvas.translateSourcePixels(number(dx), number(dy));
            dx.setValue(0.0); dy.setValue(0.0);
        }))));
        final JSpinner degrees = precisionNumber(0, -360, 360, .1, "rotateDegrees");
        numbers.add(precisionRow("Δ angle °", degrees, null, button("Rotate", () -> numericEdit(() -> {
            degrees.commitEdit(); canvas.rotateDegrees(number(degrees)); degrees.setValue(0.0);
        }))));
        final JSpinner sx = precisionNumber(100, 1, 1000, 1, "scaleWidthPercent");
        final JSpinner sy = precisionNumber(100, 1, 1000, 1, "scaleHeightPercent");
        numbers.add(precisionRow("Scale %", sx, sy, button("Scale", () -> numericEdit(() -> {
            sx.commitEdit(); sy.commitEdit(); canvas.scalePercent(number(sx), number(sy)); sx.setValue(100.0); sy.setValue(100.0);
        }))));
        sy.setToolTipText("Height percentage is used only when Lock proportions is off");
        precisionControls.add(numbers);
        for (final Component control : precisionControls.getComponents()) {
            if (control instanceof JComponent child) child.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        return precisionControls;
    }

    private static JPanel precisionRow(final String label, final JSpinner first,
            final JSpinner second, final JButton apply) {
        final JPanel row = new JPanel(new GridBagLayout());
        final GridBagConstraints c = new GridBagConstraints();
        c.gridy = 0; c.insets = new Insets(0, 2, 0, 2); c.fill = GridBagConstraints.HORIZONTAL;
        c.gridx = 0; row.add(new JLabel(label), c);
        c.weightx = 1; c.gridx = 1; row.add(first, c);
        c.gridx = 2; row.add(second == null ? new JPanel() : second, c);
        c.weightx = 0; c.gridx = 3; apply.setMargin(new Insets(3, 6, 3, 6)); row.add(apply, c);
        return row;
    }

    private static JSpinner precisionNumber(final double value, final double minimum, final double maximum,
            final double step, final String name) {
        final JSpinner spinner = new JSpinner(new SpinnerNumberModel(value, minimum, maximum, step));
        spinner.setName(name); spinner.setPreferredSize(new Dimension(68, 26)); return spinner;
    }
    private static double number(final JSpinner spinner) { return ((Number) spinner.getValue()).doubleValue(); }
    @FunctionalInterface private interface NumericEdit { void run() throws java.text.ParseException; }
    private void numericEdit(final NumericEdit edit) {
        try { edit.run(); } catch (java.text.ParseException | IllegalArgumentException error) { showError("Check adjustment", error.getMessage()); }
    }

    private JPanel landmarkForm() {
        final JPanel panel = verticalPanel();
        panel.add(wrappedLabel(
                "In Landmarks mode, click Atlas first, then the matching Tissue point. "
                + "Fits use every active pair on this exact atlas plane."));
        panel.add(wrappedLabel(
                "Similarity uses two or more pairs for rotation and uniform scale. "
                + "Global affine uses three or more non-collinear pairs to allow "
                + "unequal scale and shear. It never bends individual regions or "
                + "changes reflection, laterality, or cutting-plane tilt."));
        panel.add(buttonRow(fitLandmarks, fitLandmarksAffine,
                fitLandmarksLocalWarp, clearLocalWarp,
                button("Remove selected", this::removeLandmark),
                button("Cancel point", this::cancelAtlasPick)));
        panel.add(wrappedLabel(
                "FIT points calculate a transform. CHECK points are held out "
                + "and report a held-out residual. Designate CHECK points "
                + "before global adjustment; afterward, Undo/Reset or add a "
                + "new CHECK pair so a fitted point cannot impersonate held-out evidence."));
        panel.add(buttonRow(landmarkFitRole, landmarkCheckRole));
        panel.add(wrappedLabel(
                "Local warp bends only the copied atlas contour after global "
                + "alignment. It requires four well-spread FIT points, shows "
                + "a deformation grid, fails closed on folds/excessive "
                + "distortion, and never upgrades automatic confidence. "
                + "Changing the plane, global transform, or any point clears it."));
        panel.add(localWarpStatus);
        panel.add(landmarkCaptureStatus);
        panel.add(advancedPointEditing);

        final JPanel advanced = new JPanel(new GridBagLayout());
        final GridBagConstraints constraints =
                new GridBagConstraints();
        constraints.insets = new Insets(2, 2, 2, 2);
        constraints.fill = GridBagConstraints.HORIZONTAL;
        addField(advanced, constraints, 0, "ID", landmarkId);
        addField(advanced, constraints, 1, "Atlas X", atlasX);
        addField(advanced, constraints, 2, "Atlas Y", atlasY);
        addField(advanced, constraints, 3, "Preview X", previewX);
        addField(advanced, constraints, 4, "Preview Y", previewY);
        constraints.gridx = 0;
        constraints.gridy = 5;
        constraints.gridwidth = 2;
        advanced.add(button("Add pair", this::addLandmark), constraints);
        constraints.gridx = 2;
        advanced.add(button("Remove ID", this::removeLandmark),
                constraints);
        constraints.gridy = 6;
        constraints.gridx = 0;
        advanced.add(button(
                "Update atlas point",
                this::moveLandmarkAtlasPoint), constraints);
        constraints.gridx = 2;
        advanced.add(button(
                "Update preview point",
                this::moveLandmarkPreviewPoint), constraints);
        advancedPointForm = advanced;
        advancedPointForm.setVisible(false);
        panel.add(advancedPointForm);
        landmarkTable.setEditable(false);
        landmarkTable.setLineWrap(true);
        landmarkTable.setWrapStyleWord(true);
        landmarkTable.setText("No active landmark pairs at this level.");
        pointListDetails.setName("showPointList");
        panel.add(pointListDetails);
        landmarkTableScroll = textScroll(landmarkTable);
        landmarkTableScroll.setName("pointListScroll");
        landmarkTableScroll.setVisible(false);
        panel.add(landmarkTableScroll);
        return panel;
    }

    private void wireActions() {
        levelSlider.addChangeListener(this::levelChanged);
        sagittalTiltSlider.addChangeListener(this::sagittalTiltChanged);
        horizontalTiltSlider.addChangeListener(this::horizontalTiltChanged);
        showAtlasAnatomy.addActionListener(event -> {
            if (!updating) {
                controller.setShowAtlasAnatomy(
                        showAtlasAnatomy.isSelected());
            }
        });
        orientationUnconfirmed.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setOrientation(
                        AtlasOrientation
                                .UNCONFIRMED_PROVISIONAL_DIRECT);
            }
        });
        orientationDirect.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setOrientation(
                        AtlasOrientation
                                .CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT);
            }
        });
        orientationReflected.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setOrientation(
                        AtlasOrientation
                                .CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT);
            }
        });
        hemisphereLeft.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setHemisphere(ObservedAnatomicalHemisphere.LEFT);
            }
        });
        hemisphereRight.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setHemisphere(ObservedAnatomicalHemisphere.RIGHT);
            }
        });
        hemisphereUnsure.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) {
                setHemisphere(ObservedAnatomicalHemisphere.UNSURE);
            }
        });
        undo.addActionListener(event -> controller.undo());
        redo.addActionListener(event -> controller.redo());
        reset.addActionListener(event -> controller.reset());
        toolbarUndo.addActionListener(event -> undoForShortcut(null));
        toolbarRedo.addActionListener(event -> redoForShortcut(null));
        toolbarReset.addActionListener(event -> controller.reset());
        autoFitSection.addActionListener(event -> runCanvasEdit("Auto-fit not started", () -> {
            controller.autoFitToSection();
            if (latestModel != null && latestModel.reviewState().content().reviewedTissueSupport().isEmpty())
                startTissueCropDrawing();
        }));
        cancelSetupFit.addActionListener(event -> controller.cancelSetupAutoFit());
        makeAtlasUpright.addActionListener(event -> {
            try {
                controller.makeAtlasUpright();
            } catch (final RuntimeException error) {
                showError("Atlas not straightened", messageOf(error));
            }
        });
        toolbarClearWarp.addActionListener(event -> clearLocalWarp());
        toolbarBack.addActionListener(event -> {
            if (exportInspectorVisible) {
                showAlignmentInspector();
                setWorkflowStage(ReviewWorkflowStage.ACCEPT_EXPORT);
                return;
            }
            setWorkflowStage(workflowStage.previous());
        });
        toolbarNext.addActionListener(event ->
                setWorkflowStage(workflowStage.next()));
        toolbarSkip.addActionListener(event -> skipCurrentWorkflowStage());
        for (int index = 0; index < workflowStepButtons.length; index++) {
            final ReviewWorkflowStage stage = ReviewWorkflowStage.at(index);
            workflowStepButtons[index].addActionListener(event -> {
                if (workflowStage != stage) setWorkflowStage(stage);
            });
        }
        toolbarAccept.addActionListener(event -> acceptAndOpenExport());
        workflowGuide.addActionListener(event -> showWorkflowGuide());
        viewOptions.addActionListener(event -> viewPopup.show(
                viewOptions, 0, viewOptions.getHeight()));
        suggestBoundaryFit.addActionListener(event -> {
            if (latestModel != null && latestModel.boundaryFit().active()) {
                resumeBoundaryFitInteraction();
            } else {
                startBoundaryFitDraft();
            }
        });
        restartBoundaryFit.addActionListener(event ->
                startBoundaryFitDraft());
        skipBoundaryFitStage.addActionListener(event ->
                skipBoundaryFitStage());
        boundaryFitSeparateAxes.addActionListener(event -> {
            if (!updating && latestModel != null
                    && latestModel.boundaryFit().draft().isPresent()) {
                runCanvasEdit("Fit model not changed", () ->
                        controller.setBoundaryFitModel(
                                boundaryFitSeparateAxes.isSelected()
                                        ? BoundaryFitModel.ORTHOGONAL_XY
                                        : BoundaryFitModel.SIMILARITY));
            }
        });
        applyBoundaryFit.addActionListener(event ->
                runCanvasEdit("Border fit not applied",
                        controller::applyBoundaryFit));
        cancelBoundaryFit.addActionListener(event ->
                controller.cancelBoundaryFit());
        includeBoundaryFitMatch.addActionListener(event -> {
            final BoundaryFitAnchor anchor = selectedBoundaryFitAnchor();
            if (anchor != null) {
                runCanvasEdit("Boundary match not changed", () ->
                        controller.setBoundaryFitAnchorIncluded(
                                anchor.id(), !anchor.included()));
            }
        });
        removeBoundaryFitMatch.addActionListener(event -> {
            final BoundaryFitAnchor anchor = selectedBoundaryFitAnchor();
            if (anchor != null) {
                runCanvasEdit("Boundary match not cleared", () ->
                        controller.clearBoundaryFitAnchor(anchor.id()));
            }
        });
        suggestBoundaryWarpPairs.addActionListener(event -> {
            if (latestModel != null && latestModel.boundaryWarp().active()) {
                resumeBoundaryWarpInteraction();
            } else {
                startBoundaryWarpDraft();
            }
        });
        resuggestBoundaryWarpPairs.addActionListener(event ->
                runCanvasEdit("Automatic border warp not started", () -> controller.snapAndWarpToTissueBorder(
                        activeWarpSide(), selectedBoundaryDensity(),
                        includeOppositeHalfRemnant.isSelected())));
        resetBoundaryWarpRequestedMoves.addActionListener(event ->
                runCanvasEdit("Point edits not reset",
                        controller::resetBoundaryWarpRequestedMoves));
        skipBoundaryWarpStage.addActionListener(event ->
                skipBoundaryWarpStage());
        applyInteriorStage.setName("applyInteriorStage");
        applyInteriorStage.addActionListener(event -> {
            canvas.cancelTransientGesture();
            setWorkflowStage(ReviewWorkflowStage.STRUCTURE);
        });
        skipInteriorStage.addActionListener(event ->
                skipInteriorStage());
        includeOppositeHalfRemnant.addActionListener(event -> {
            if (!updating && latestModel != null
                    && latestModel.reviewState().content()
                            .reviewSectionMode() == ReviewSectionMode.HALF) {
                final boolean restartDraft = latestModel.boundaryWarp()
                        .active();
                runCanvasEdit("Half remnant not changed", () ->
                {
                    controller.setHalfAtlasCoverage(
                                includeOppositeHalfRemnant.isSelected()
                                        ? HalfAtlasCoverage
                                                .INCLUDE_OPPOSITE_REMNANT
                                        : HalfAtlasCoverage
                                                .VISIBLE_SIDE_ONLY);
                    if (restartDraft) {
                        controller.previewBoundaryWarpOnEntry(activeWarpSide(),
                                selectedBoundaryDensity(), includeOppositeHalfRemnant.isSelected());
                    }
                });
            }
        });
        calculateBoundaryWarp.addActionListener(event ->
                runCanvasEdit("Border preview not calculated",
                        controller::calculateBoundaryWarpPreview));
        applyBoundaryWarp.addActionListener(event ->
                runCanvasEdit("Border warp not applied",
                        controller::applyBoundaryWarp));
        stopBoundaryWarp.addActionListener(event -> controller.stopBoundaryWarpCalculation());
        cancelBoundaryWarp.addActionListener(event -> {
            if (!controller.boundaryWarpState().loading()) controller.discardBoundaryWarpDraft();
        });
        previousBorderDraft.addActionListener(event -> {
            final StringBuilder text = new StringBuilder("Previous draft retained for reference; it cannot be applied to changed geometry.\n");
            for (final var request : controller.archivedBoundaryWarpDraft().drafts()) {
                text.append("\nRevision ").append(request.contentRevision()).append(" • ").append(request.targetSide()).append("\n");
                for (final var match : request.matches()) text.append(match.id()).append(match.included() ? " included " : " ignored ")
                        .append("atlas ").append(match.atlasPreviewPoint()).append(" → tissue ").append(match.tissuePreviewPoint()).append("\n");
            }
            final javax.swing.JTextArea area = new javax.swing.JTextArea(text.toString(), 16, 60);
            area.setEditable(false);
            javax.swing.JOptionPane.showMessageDialog(this, new javax.swing.JScrollPane(area), "Previous border draft", javax.swing.JOptionPane.INFORMATION_MESSAGE);
        });
        includeBoundaryWarpMatch.addActionListener(event -> runCanvasEdit("Border points not changed",
                () -> controller.setBoundaryWarpMatchesIncluded(selectedBoundaryWarpMatchIds, false)));
        restoreBoundaryWarpMatches.addActionListener(event -> runCanvasEdit("Border points not changed",
                () -> controller.setBoundaryWarpMatchesIncluded(selectedBoundaryWarpMatchIds, true)));
        removeBoundaryWarpMatch.addActionListener(event -> runCanvasEdit("Border points not removed",
                () -> controller.removeBoundaryWarpMatches(selectedBoundaryWarpMatchIds)));
        showPointLabels.addActionListener(event -> canvas
                .setLandmarkLabelsVisible(showPointLabels.isSelected()));
        showDeformationGrid.addActionListener(event -> canvas
                .setDeformationGridVisible(
                        showDeformationGrid.isSelected()));
        showDisplacementLines.addActionListener(event -> canvas
                .setDisplacementLinesVisible(
                        showDisplacementLines.isSelected()));
        tissueClipping.addActionListener(event -> {
            if (!updating) {
                try {
                    controller.setTissueClippingEnabled(
                            tissueClipping.isSelected());
                } catch (final RuntimeException error) {
                    tissueClipping.setSelected(latestModel.reviewState()
                            .content().tissueClippingEnabled());
                    showError("Tissue clipping not changed", messageOf(error));
                }
            }
        });
        editTissueCrop.addActionListener(event -> {
            canvas.setTissueSupportEditing(editTissueCrop.isSelected());
            if (editTissueCrop.isSelected()) {
                activatePointsTool();
                compactStatus.setText(
                        "Edit crop — drag nodes; Shift-click an edge to insert; Option-click a node to delete");
            }
        });
        selectedGuideColor.addActionListener(event ->
                chooseGuideColor(true));
        dimGuideColor.addActionListener(event ->
                chooseGuideColor(false));
        guideThickness.addChangeListener(event -> {
            final double value = ((Number) guideThickness.getValue())
                    .doubleValue();
            preferences.putDouble("guide-thickness", value);
            canvas.setRegionStyle(canvas.selectedRegionColor(),
                    canvas.dimRegionColor(), value);
        });
        overlayOpacity.addChangeListener(event -> canvas.setOverlayOpacity(
                overlayOpacity.getValue() / 100.0));
        pointListDetails.addActionListener(event -> {
            landmarkTableScroll.setVisible(pointListDetails.isSelected());
            pointListDetails.setText(pointListDetails.isSelected()
                    ? "Hide point list" : "Show point list…");
            revalidate();
        });
        structureControlDensity.addActionListener(event ->
                updateHandleButtonLabels());
        structureRoiSize.addChangeListener(event -> {
            structureRoiSizeValue.setText(
                    structureRoiSize.getValue() + "%");
            if (!updating) {
                updateStructureSliders();
            }
        });
        structureBladeGap.addChangeListener(event -> {
            final int value = structureBladeGap.getValue();
            structureBladeGapValue.setText((value > 0 ? "+" : "")
                    + value + "%");
            if (!updating) {
                updateStructureSliders();
            }
        });
        interiorDotDensity.addActionListener(event ->
                updateHandleButtonLabels());
        boundaryControlDensity.addActionListener(event ->
                updateBoundaryWarpButtonLabel());
        sectionMode.addActionListener(event -> commitSectionModeSelection(
                sectionMode.getSelectedItem()));
        final KeyAdapter sectionModeEscapeTracker = new KeyAdapter() {
            @Override
            public void keyPressed(final KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    sectionModePopupEscapePressed = true;
                }
            }
        };
        sectionMode.addKeyListener(sectionModeEscapeTracker);
        sectionModePopupList().ifPresent(list ->
                list.addKeyListener(sectionModeEscapeTracker));
        sectionMode.addPopupMenuListener(new PopupMenuListener() {
            private boolean cancelled;

            @Override
            public void popupMenuWillBecomeVisible(
                    final PopupMenuEvent event) {
                cancelled = false;
                sectionModePopupEscapePressed = false;
                retainedSectionModePopupSelection = null;
            }

            @Override
            public void popupMenuWillBecomeInvisible(
                    final PopupMenuEvent event) {
                if (cancelled && sectionModePopupEscapePressed) {
                    restoreCurrentSectionModeSelection();
                    retainedSectionModePopupSelection = null;
                    return;
                }
                if (retainedSectionModePopupSelection == null) {
                    final Object popupSelection =
                            popupSectionModeSelection();
                    if (popupSelection instanceof ReviewSectionMode mode) {
                        retainedSectionModePopupSelection = mode;
                    }
                }
                commitVisuallyRetainedSectionModeSelection();
            }

            @Override
            public void popupMenuCanceled(final PopupMenuEvent event) {
                cancelled = true;
                if (!sectionModePopupEscapePressed) {
                    final Object popupSelection = popupSectionModeSelection();
                    if (popupSelection instanceof ReviewSectionMode mode) {
                        retainedSectionModePopupSelection = mode;
                    }
                }
            }
        });
        setupGuideSearch.addActionListener(event -> {
            if (!updating) {
                selectGuideSearchValue(setupGuideSearch, false,
                        event.getActionCommand());
            }
        });
        setupGuideSearch.addItemListener(event -> {
            synchronizeGuideEditorSelection(setupGuideSearch, event);
            commitGuideItemSelection(setupGuideSearch, event, false);
        });
        installGuideModelCommit(setupGuideSearch, false);
        installGuidePopupCommit(setupGuideSearch, false);
        selectSetupOtherGuide.addActionListener(event ->
                selectGuideQuery(setupOtherGuideQuery.getText(), false));
        setupOtherGuideQuery.addActionListener(event ->
                selectGuideQuery(setupOtherGuideQuery.getText(), false));
        guideSearch.addActionListener(event -> {
            if (!updating) {
                selectGuideSearchValue(guideSearch, true,
                        event.getActionCommand());
            }
        });
        guideSearch.addItemListener(event -> {
            synchronizeGuideEditorSelection(guideSearch, event);
            commitGuideItemSelection(guideSearch, event, true);
        });
        installGuideModelCommit(guideSearch, true);
        installGuidePopupCommit(guideSearch, true);
        fitLandmarks.addActionListener(event -> fitActiveLandmarks());
        fitLandmarksToolbar.addActionListener(event -> fitActiveLandmarks());
        fitLandmarksAffine.addActionListener(event -> fitActiveLandmarksAffine());
        fitLandmarksLocalWarp.addActionListener(
                event -> fitActiveLandmarksLocalWarp());
        fitLocalWarpToolbar.addActionListener(
                event -> fitActiveLandmarksLocalWarp());
        clearLocalWarp.addActionListener(event -> clearInteriorInternalWarp());
        activeAtlasLeft.addActionListener(event -> {
            if (!updating && activeAtlasLeft.isSelected()) {
                activateAtlasSide(
                        ManualHemisphereWarp2D.AtlasSide.LEFT);
            }
        });
        activeAtlasRight.addActionListener(event -> {
            if (!updating && activeAtlasRight.isSelected()) {
                activateAtlasSide(
                        ManualHemisphereWarp2D.AtlasSide.RIGHT);
            }
        });
        seedAtlasLeftHandles.addActionListener(event ->
                replaceSelectedStructureControls());
        clearSelectedStructure.addActionListener(event ->
                clearSelectedStructureControls());
        calculateStructureChanges.addActionListener(event ->
                runCanvasEdit("Structure preview not calculated",
                        controller::calculateStructureAdjustmentPreview));
        applyStructureChanges.addActionListener(event ->
                runCanvasEdit("Structure changes not applied",
                        controller::applyStructureChanges));
        useValidStructurePreview.addActionListener(event ->
                runCanvasEdit("Valid Structure preview not adopted",
                        controller::useValidStructurePreviewAsDraft));
        resetHighlightedStructureUnit.addActionListener(event ->
                runCanvasEdit("Highlighted Structure unit not reset",
                        controller::resetHighlightedStructureUnit));
        cancelStructureChanges.addActionListener(event ->
                controller.cancelStructureChanges());
        skipStructureStage.addActionListener(event ->
                skipStructureStage());
        previewExportedRoi.addActionListener(event -> canvas
                .setExportedRoiPreviewVisible(
                        previewExportedRoi.isSelected()));
        updateInteriorDots.addActionListener(event ->
                replaceInteriorGridControls());
        resuggestBoundary.addActionListener(event ->
                resuggestBoundaryControls());
        drawTissueCrop.addActionListener(event -> startTissueCropDrawing());
        undoSectionOutline.setName("undoSectionOutline");
        undoSectionOutline.addActionListener(event -> canvas.undoSectionOutlineStroke());
        editSectionOutline.setName("editSectionOutline");
        editSectionOutline.addActionListener(event -> {
            if (canvas.tissueSupportTracing()) {
                compactStatus.setText("Finish or Cancel the outline draft before editing the applied outline.");
                return;
            }
            final boolean editing = !canvas.tissueSupportEditing();
            editTissueCrop.setSelected(editing);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            canvas.setTissueSupportEditing(editing);
            editSectionOutline.setText(editing ? "Done editing outline" : "Edit outline");
            compactStatus.setText(editing
                    ? "Drag cyan points. Shift-click an edge to add a point; Alt-click to remove."
                    : "Section outline kept. Continue to border fitting when ready.");
        });
        finishTissueCrop.addActionListener(event ->
                finishTissueCropDrawing());
        cancelTissueCropDraw.addActionListener(event ->
                cancelTissueCropDrawing());
        addInteriorPoint.addActionListener(event ->
                toggleInteriorPointPlacement());
        cancelInteriorCalculation.addActionListener(event -> {
            if (controller.cancelManualWarpCalculation()) {
                setInteriorActionStatus(
                        "Calculation cancelled. Your previous alignment and dots are kept.");
            }
        });
        pinInteriorPoint.addActionListener(
                event -> {
                    if (controller.manualWarpCalculationRunning()) {
                        return;
                    }
                    runCanvasEdit(
                            "Point not pinned",
                            () ->
                                    controller.setManualWarpControlPinned(
                                            canvas.selectedManualWarpControlId().orElseThrow(),
                                            true));
                });
        releaseInteriorPoint.addActionListener(
                event -> {
                    if (controller.manualWarpCalculationRunning()) {
                        return;
                    }
                    runCanvasEdit(
                            "Point not released",
                            () ->
                                    controller.setManualWarpControlPinned(
                                            canvas.selectedManualWarpControlId().orElseThrow(),
                                            false));
                });
        targetNone.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                controller.clearSelectedAtlasRegion();
                activatePointsTool();
            }
        });
        targetDg.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                selectTarget("DG");
            }
        });
        targetDgSg.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                selectTarget("DG-sg");
            }
        });
        targetHpf.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                selectTarget("HPF");
            }
        });
        targetVs.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                selectTarget("VS");
            }
        });
        targetCc.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                selectTarget("cc");
            }
        });
        selectOtherGuide.addActionListener(event ->
                selectGuideQuery(otherGuideAcronym.getText(), true));
        otherGuideAcronym.addActionListener(event ->
                selectGuideQuery(otherGuideAcronym.getText(), true));
        showBefore.addActionListener(event -> canvas.setComparisonMode(
                ReviewCanvas.ComparisonMode.BEFORE));
        showAfter.addActionListener(event -> canvas.setComparisonMode(
                ReviewCanvas.ComparisonMode.AFTER));
        showCompare.addActionListener(event -> canvas.setComparisonMode(
                ReviewCanvas.ComparisonMode.COMPARE));
        landmarkFitRole.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                setSelectedLandmarkRole(LandmarkRole.FIT);
            }
        });
        landmarkCheckRole.addItemListener(event -> {
            if (!updating && event.getStateChange() == ItemEvent.SELECTED) {
                setSelectedLandmarkRole(LandmarkRole.CHECK);
            }
        });
        advancedPointEditing.addActionListener(event -> {
            advancedPointForm.setVisible(advancedPointEditing.isSelected());
            advancedPointEditing.setText(advancedPointEditing.isSelected()
                    ? "Hide advanced point editing"
                    : "Advanced point editing…");
            revalidate();
        });
        automaticDetails.addActionListener(event -> {
            automaticProvenanceScroll.setVisible(
                    automaticDetails.isSelected());
            automaticDetails.setText(automaticDetails.isSelected()
                    ? "Hide technical provenance"
                    : "Technical provenance…");
            revalidate();
        });
        transformTool.addActionListener(event -> {
            panTool.setSelected(false);
            cancelBoundaryFitIfActive();
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
            updateBoundaryFitPanelVisibility();
        });
        borderTool.addActionListener(event -> {
            panTool.setSelected(false);
            if (latestModel != null && latestModel.boundaryFit().active()) {
                controller.cancelBoundaryFit();
            }
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.BORDER);
            updateBoundaryFitPanelVisibility();
            if (latestModel != null
                    && !latestModel.boundaryWarp().active()) {
                runCanvasEdit("Border tool not started", () ->
                        controller.previewBoundaryWarpOnEntry(activeWarpSide(),
                                selectedBoundaryDensity(),
                                includeOppositeHalfRemnant.isSelected()));
            }
        });
        pointsTool.addActionListener(event -> {
            panTool.setSelected(false);
            cancelBoundaryFitIfActive();
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            updateBoundaryFitPanelVisibility();
        });
        panTool.addActionListener(event -> {
            if (panTool.isSelected()) {
                canvas.setInteractionTool(ReviewCanvas.InteractionTool.PAN);
            } else {
                restoreWorkflowInteractionToolAfterPan();
            }
            updateBoundaryFitPanelVisibility();
        });
        warnings.addActionListener(event -> {
            if (!updating) {
                controller.setWarningsAcknowledged(
                        warnings.isSelected());
            }
        });
        accept.addActionListener(event -> acceptAndOpenExport());
        revoke.addActionListener(
                event -> controller.revokeAcceptance());
        refineManually.addActionListener(event -> controller.enterManualRefinement());
        guidedManualWizard.addActionListener(
                event -> openGuidedManualWizard());
    }

    private Object popupSectionModeSelection() {
        final Optional<JList<?>> popupList = sectionModePopupList();
        if (popupList.isPresent()
                && popupList.orElseThrow().getSelectedValue() != null) {
            return popupList.orElseThrow().getSelectedValue();
        }
        return sectionMode.getSelectedItem();
    }

    private Optional<JList<?>> sectionModePopupList() {
        final Object accessiblePopup = sectionMode.getUI()
                .getAccessibleChild(sectionMode, 0);
        if (accessiblePopup instanceof ComboPopup popup) {
            return Optional.of(popup.getList());
        }
        return Optional.empty();
    }

    private void commitSectionModeSelection(final Object selection) {
        if (updating || !(selection instanceof ReviewSectionMode mode)) {
            return;
        }
        try {
            updating = true;
            try {
                sectionMode.setSelectedItem(mode);
            } finally {
                updating = false;
            }
            controller.setReviewSectionMode(mode);
            newSectionNeedsShapeReview = false;
            refreshWorkflowNotice();
            lastRenderedSectionMode = mode;
            retainedSectionModePopupSelection = null;
            transformTool.setSelected(true);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
            compactStatus.setText(
                    "Place the atlas first — drag its body or resize handles; Shift keeps proportions; choose Points when ready");
        } catch (final RuntimeException error) {
            updating = true;
            try {
                sectionMode.setSelectedItem(latestModel.reviewState()
                        .content().reviewSectionMode());
            } finally {
                updating = false;
            }
            showError("Section mode not changed", messageOf(error));
        }
    }

    private void restoreCurrentSectionModeSelection() {
        final ReviewSectionMode current = controller.state().content()
                .reviewSectionMode();
        updating = true;
        try {
            sectionMode.setSelectedItem(current);
        } finally {
            updating = false;
        }
        lastRenderedSectionMode = current;
    }

    /**
     * Some accessibility clients close a combo popup through its disclosure
     * button. Swing reports that close as a popup cancellation even though the
     * combo box visibly retains the chosen item. Keep the review content and
     * the visible selection atomic; a real Escape cancellation retains the
     * previously rendered item and therefore remains a no-op.
     *
     * @return {@code true} when a visible/model mismatch was found
     */
    private boolean commitVisuallyRetainedSectionModeSelection() {
        if (updating || latestModel == null) {
            return false;
        }
        final Object selection = retainedSectionModePopupSelection != null
                ? retainedSectionModePopupSelection
                : sectionMode.getSelectedItem();
        if (!(selection instanceof ReviewSectionMode selected)) {
            return false;
        }
        final ReviewSectionMode current = controller.state().content()
                .reviewSectionMode();
        if (selected == current) {
            if (sectionMode.getSelectedItem() != selected) {
                restoreCurrentSectionModeSelection();
            }
            retainedSectionModePopupSelection = null;
            return false;
        }
        commitSectionModeSelection(selected);
        return true;
    }

    private void openGuidedManualWizard() {
        if (latestModel == null) {
            showError("Guided manual alignment",
                    "The review image is not ready yet.");
            return;
        }
        if (!latestModel.reviewState().content().workflowMode()
                .permitsManualEdits()) {
            showError("Guided manual alignment",
                    "Enter manual refinement before opening the guided workflow.");
            return;
        }
        if (guidedManualPanel == null) {
            guidedManualPanel = new GuidedManualWizardPanel(
                    controller, latestModel);
            guidedManualPanel.setCloseHandler(this::showReviewWorkflow);
            guidedManualPanel.setWorkflowAppliedHandler(() -> {
                showReviewWorkflow();
                openFineAnatomyWarpAfterGuidedCandidate();
            });
            workflowSurface.add(guidedManualPanel, "guided");
        } else {
            guidedManualPanel.updateModel(latestModel);
        }
        workflowCards.show(workflowSurface, "guided");
        workflowSurface.revalidate();
        workflowSurface.repaint();
    }

    private void showReviewWorkflow() {
        workflowCards.show(workflowSurface, "review");
        workflowSurface.revalidate();
        workflowSurface.repaint();
    }

    private void acceptAndOpenExport() {
        if (canvas.tissueSupportTracing()) {
            compactStatus.setText("Finish or Cancel the section outline before accepting alignment. Your draft is kept.");
            return;
        }
        if (commitVisuallyRetainedSectionModeSelection()) {
            compactStatus.setText(
                    "Section type applied — recheck alignment before accepting");
            compactStatus.setToolTipText(
                    "The visible section type had not reached the review content. It is now applied; recheck the alignment before Accept.");
            return;
        }
        final Optional<org.atlasalign.application.AcceptedAlignmentSnapshot>
                existing = controller.acceptedAlignment();
        if (existing.isPresent()) {
            showExportInspector(existing.orElseThrow());
            return;
        }
        controller.accept().ifPresent(this::showExportInspector);
    }

    private void showExportInspector(
            final org.atlasalign.application.AcceptedAlignmentSnapshot
                    acceptedSnapshot) {
        if (exportPanel == null) {
            return;
        }
        exportPanel.setAcceptedAlignment(acceptedSnapshot);
        exportInspectorVisible = true;
        inspectorCards.show(inspectorSurface, "export");
        inspectorSurface.revalidate();
        inspectorSurface.repaint();
    }

    private void showAlignmentInspector() {
        exportInspectorVisible = false;
        inspectorCards.show(inspectorSurface, manualRegionMode ? "manualRegion" : "alignment");
        inspectorSurface.revalidate();
        inspectorSurface.repaint();
    }

    boolean guidedManualWorkflowVisible() {
        return guidedManualPanel != null && guidedManualPanel.isVisible();
    }

    void openFineAnatomyWarpAfterGuidedCandidate() {
        activatePointsTool();
        setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                "Reviewer-chosen plane loaded. Choose a structure, set N, "
                + "select the active atlas side, and drag its hollow tissue "
                + "endpoints. Each side is refined independently; no candidate "
                + "score or automatic confidence was created."));
    }

    /** Navigation only: retain every authored draft, and return to the previous step after the check. */
    public void openCuttingPlaneReview(final Runnable onReturn) {
        if (cuttingPlaneReturn == null) beforePlaneCheck = workflowStage;
        cuttingPlaneReturn = java.util.Objects.requireNonNull(onReturn);
        setWorkflowStage(ReviewWorkflowStage.SETUP_AND_PLANE, false);
        cuttingPlaneHelp.setSelected(true); cuttingPlaneGuide.setVisible(true); returnToCci.setVisible(true); analysisReturnRail.setVisible(true);
        revalidate();
        javax.swing.SwingUtilities.invokeLater(() -> cuttingPlaneGuide.scrollRectToVisible(
                new java.awt.Rectangle(0, 0, cuttingPlaneGuide.getWidth(), cuttingPlaneGuide.getHeight())));
    }

    private void planeSliderChanged(final JSlider slider) {
        if (updating) return;
        if (!slider.getValueIsAdjusting()) {
            planeSliderTimer.stop();
            flushPlaneSliders();
        } else if (!planeSliderTimer.isRunning()) {
            planeSliderTimer.setRepeats(false);
            planeSliderTimer.start();
        }
    }

    private void flushPlaneSliders() {
        // Snapshot every thumb before a controller publication updates the panel.
        final int level = levelSlider.getValue();
        final double sagittal = ((Number) leftRightTiltValue.getValue()).doubleValue();
        final double horizontal = ((Number) topBottomTiltValue.getValue()).doubleValue();
        controller.setCoronalLevel(level);
        controller.setSagittalTiltDegrees(sagittal);
        controller.setHorizontalTiltDegrees(horizontal);
    }

    private void levelChanged(final ChangeEvent ignored) {
        planeSliderChanged(levelSlider);

    }

    /** Package-visible target for the active-window Left/Right dispatcher. */
    void nudgeCoronalLevel(final int delta) {
        if (displayGeometryBlocked) return;
        if (manualRegionMode) {
            if (latestModel != null) controller.setCoronalLevel(Math.max(0,
                    Math.min(AllenCoronalLevel.PLANE_COUNT - 1, latestModel.coronalLevel() + delta)));
            return;
        }
        if (delta == 0 || !levelSlider.isEnabled()) {
            return;
        }
        levelSlider.setValue(Math.max(levelSlider.getMinimum(),
                Math.min(levelSlider.getMaximum(),
                        levelSlider.getValue() + delta)));
    }

    private void sagittalTiltChanged(final ChangeEvent ignored) {
        if (!updating) { updating = true; try { leftRightTiltValue.setValue((double) sagittalTiltSlider.getValue()); } finally { updating = false; } }
        planeSliderChanged(sagittalTiltSlider);
    }

    private void horizontalTiltChanged(final ChangeEvent ignored) {
        if (!updating) { updating = true; try { topBottomTiltValue.setValue((double) horizontalTiltSlider.getValue()); } finally { updating = false; } }
        planeSliderChanged(horizontalTiltSlider);
    }

    private void adjustSagittalTilt(final int delta) {
        controller.setSagittalTiltDegrees(Math.max(
                sagittalTiltSlider.getMinimum(), Math.min(
                        sagittalTiltSlider.getMaximum(),
                        ((Number) leftRightTiltValue.getValue()).doubleValue() + delta)));
    }

    private void adjustHorizontalTilt(final int delta) {
        controller.setHorizontalTiltDegrees(Math.max(
                horizontalTiltSlider.getMinimum(), Math.min(
                        horizontalTiltSlider.getMaximum(),
                        ((Number) topBottomTiltValue.getValue()).doubleValue() + delta)));
    }

    private void addLandmark() {
        try {
            controller.addLandmark(
                    landmarkId.getText(),
                    new Point2D(
                            number(atlasX), number(atlasY)),
                    new Point2D(
                            number(previewX), number(previewY)));
        } catch (final RuntimeException error) {
            showError("Landmark not added", messageOf(error));
        }
    }

    private void removeLandmark() {
        try {
            controller.removeLandmark(landmarkId.getText());
        } catch (final RuntimeException error) {
            showError("Landmark not removed", messageOf(error));
        }
    }

    private void moveLandmarkAtlasPoint() {
        try {
            controller.moveLandmarkAtlasPoint(
                    landmarkId.getText(),
                    new Point2D(number(atlasX), number(atlasY)));
        } catch (final RuntimeException error) {
            showError("Landmark not updated", messageOf(error));
        }
    }

    private void moveLandmarkPreviewPoint() {
        try {
            moveTissueEndpoint(
                    landmarkId.getText().trim(),
                    new Point2D(
                            number(previewX), number(previewY)));
        } catch (final RuntimeException error) {
            showError("Landmark not updated", messageOf(error));
        }
    }

    private void moveTissueEndpoint(
            final String identifier,
            final Point2D point) {
        try {
            modelLandmark(identifier).orElseThrow(
                    () -> new IllegalArgumentException(
                            "Active landmark not found: " + identifier));
            controller.moveLandmarkPreviewPoint(identifier, point);
        } catch (final RuntimeException error) {
            showError("Landmark not updated", messageOf(error));
        }
    }

    private boolean addClickedLandmark(
            final Point2D atlasPoint,
            final Point2D previewPoint) {
        try {
            final String identifier = controller.addClickedLandmark(
                    atlasPoint, previewPoint);
            landmarkId.setText(identifier);
            atlasX.setText(numberText(atlasPoint.x()));
            atlasY.setText(numberText(atlasPoint.y()));
            previewX.setText(numberText(previewPoint.x()));
            previewY.setText(numberText(previewPoint.y()));
            updating = true;
            try {
                landmarkFitRole.setSelected(true);
            } finally {
                updating = false;
            }
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Added " + identifier
                    + " as FIT. Add another pair, or mark selected points "
                    + "as CHECK before fitting."));
            return true;
        } catch (final RuntimeException error) {
            showError("Landmark not added", messageOf(error));
            return false;
        }
    }

    private void fitActiveLandmarks() {
        try {
            controller.fitActiveLandmarks();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "MANUAL_LANDMARKS similarity fit applied; use Undo to revert."));
        } catch (final RuntimeException error) {
            showError("Landmark fit not applied", messageOf(error));
        }
    }

    private void fitActiveLandmarksAffine() {
        try {
            controller.fitActiveLandmarksAffine();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "MANUAL_LANDMARKS global affine fit applied; use Undo to revert."));
        } catch (final RuntimeException error) {
            showError("Global affine fit not applied", messageOf(error));
        }
    }

    private void fitActiveLandmarksLocalWarp() {
        try {
            controller.fitActiveLandmarksLocalWarp();
            pointsTool.setSelected(true);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "MANUAL_LOCAL_WARP applied from FIT points. The cyan grid "
                    + "shows atlas deformation; CHECK residuals remain held out. "
                    + "Use Undo or Clear local warp to revert."));
        } catch (final RuntimeException error) {
            showError("Local warp not applied", messageOf(error));
        }
    }

    private void clearLocalWarp() {
        try {
            controller.clearLocalWarp();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Reviewer-controlled local/hemisphere warp cleared; "
                    + "global alignment retained."));
        } catch (final RuntimeException error) {
            showError("Local warp not cleared", messageOf(error));
        }
    }

    private void clearInteriorInternalWarp() {
        try {
            controller.clearInternalLandmarkWarp();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Internal landmark warp cleared; the outer-border alignment stays locked."));
        } catch (final RuntimeException error) {
            showError("Internal warp not cleared", messageOf(error));
        }
    }

    private void selectTarget(final String acronym) {
        selectTarget(acronym, true);
    }

    private void selectTarget(
            final String acronym,
            final boolean activatePoints) {
        try {
            controller.selectAtlasRegionExactAcronym(acronym);
            if (activatePoints) {
                activatePointsTool();
            }
        } catch (final RuntimeException error) {
            showError("Atlas target not selected", messageOf(error));
            updating = true;
            try {
                targetNone.setSelected(true);
            } finally {
                updating = false;
            }
        }
    }

    private void selectGuideSearchValue(
            final JComboBox<String> search,
            final boolean activatePoints,
            final String actionCommand) {
        /*
         * Editable combo boxes emit "comboBoxChanged" for a popup choice and
         * "comboBoxEdited" for text committed by the editor.  On native
         * macOS Swing, the popup selection can arrive before the editor has
         * copied the selected value.  Reading the editor unconditionally
         * therefore replays the old "All structures" value and silently
         * clears the structure target.  Preserve typed search while making a
         * popup choice authoritative for its own event.
         */
        final boolean popupChoice = search.isPopupVisible()
                || "comboBoxChanged".equals(actionCommand);
        final Object item = search.isEditable() && !popupChoice
                ? search.getEditor().getItem()
                : search.getSelectedItem();
        if (search.isEditable() && popupChoice && item != null) {
            final boolean previousUpdating = updating;
            updating = true;
            try {
                search.getEditor().setItem(item);
            } finally {
                updating = previousUpdating;
            }
        }
        final String requested = item == null ? ""
                : item.toString().trim();
        selectGuideQuery(requested, activatePoints);
    }

    private void selectGuideQuery(
            final String query,
            final boolean activatePoints) {
        final String requested = Objects.requireNonNull(query, "query")
                .trim();
        if (requested.isEmpty()) {
            return;
        }
        if (requested.equalsIgnoreCase("All structures")) {
            controller.clearSelectedAtlasRegion();
            if (activatePoints) {
                activatePointsTool();
            }
            return;
        }
        final int separator = requested.indexOf(" — ");
        final String acronym = separator > 0
                ? requested.substring(0, separator).trim() : requested;
        if (controller.resolveExactAtlasRegion(acronym).isPresent()) {
            selectTarget(acronym, activatePoints);
            return;
        }
        final java.util.List<SelectedAtlasRegion> matches =
                controller.searchAtlasRegions(requested, 20);
        if (matches.isEmpty()) {
            showError("Atlas guide not found",
                    "No atlas structure matched that search. Try an acronym such as DG-sg or part of a structure name.");
            return;
        }
        final boolean previousUpdating = updating;
        updating = true;
        try {
            for (final JComboBox<String> combo : java.util.List.of(
                    setupGuideSearch, guideSearch)) {
                combo.removeAllItems();
                combo.addItem("All structures");
                for (final SelectedAtlasRegion match : matches) {
                    combo.addItem(match.acronym() + " — " + match.name());
                }
                combo.setSelectedIndex(1);
            }
        } finally {
            updating = previousUpdating;
        }
        selectTarget(matches.get(0).acronym(), activatePoints);
    }

    private void synchronizeGuideEditorSelection(
            final JComboBox<String> search,
            final ItemEvent event) {
        if (updating || !search.isEditable()
                || event.getStateChange() != ItemEvent.SELECTED
                || event.getItem() == null) {
            return;
        }
        final boolean previousUpdating = updating;
        updating = true;
        try {
            search.getEditor().setItem(event.getItem());
        } finally {
            updating = previousUpdating;
        }
    }

    private void commitGuideItemSelection(
            final JComboBox<String> search,
            final ItemEvent event,
            final boolean activatePoints) {
        if (updating || event.getStateChange() != ItemEvent.SELECTED
                || event.getItem() == null) {
            return;
        }
        selectGuideSearchValue(search, activatePoints,
                "comboBoxChanged");
    }

    private void installGuidePopupCommit(
            final JComboBox<String> search,
            final boolean activatePoints) {
        final KeyAdapter escapeTracker = new KeyAdapter() {
            @Override
            public void keyPressed(final KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    search.putClientProperty("guidePopupEscapePressed",
                            Boolean.TRUE);
                }
            }
        };
        search.addKeyListener(escapeTracker);
        comboPopupList(search).ifPresent(list ->
                list.addKeyListener(escapeTracker));
        search.addPopupMenuListener(new PopupMenuListener() {
            private Object selectionAtOpen;
            private boolean cancelled;

            @Override
            public void popupMenuWillBecomeVisible(
                    final PopupMenuEvent event) {
                selectionAtOpen = search.getSelectedItem();
                cancelled = false;
                search.putClientProperty("guidePopupEscapePressed",
                        Boolean.FALSE);
            }

            @Override
            public void popupMenuWillBecomeInvisible(
                    final PopupMenuEvent event) {
                if (cancelled) {
                    return;
                }
                /*
                 * A popup-close event is an explicit reviewer choice.  Do
                 * not discard it merely because a model render overlapped
                 * the native macOS close notification; the selected model
                 * value remains authoritative and the controller will make
                 * a repeated choice a no-op.
                 */
                commitPopupGuideSelection(search, activatePoints);
            }

            @Override
            public void popupMenuCanceled(final PopupMenuEvent event) {
                cancelled = true;
                if (Boolean.TRUE.equals(search.getClientProperty(
                        "guidePopupEscapePressed"))) {
                    search.setSelectedItem(selectionAtOpen);
                    return;
                }
                /*
                 * Aqua sometimes reports a mouse-selected row as a canceled
                 * popup when focus moves back to the canvas.  Commit only if
                 * the model selection actually changed; Escape and an
                 * unchanged popup remain true no-ops.
                 */
                if (!Objects.equals(selectionAtOpen,
                        search.getSelectedItem())) {
                    commitPopupGuideSelection(search, activatePoints);
                }
            }
        });
    }

    private void installGuideModelCommit(
            final JComboBox<String> search,
            final boolean activatePoints) {
        search.getModel().addListDataListener(new ListDataListener() {
            @Override
            public void intervalAdded(final ListDataEvent event) {
                // Item-list mutations occur only during guarded rendering.
            }

            @Override
            public void intervalRemoved(final ListDataEvent event) {
                // Item-list mutations occur only during guarded rendering.
            }

            @Override
            public void contentsChanged(final ListDataEvent event) {
                if (!updating && search.getSelectedItem() != null) {
                    selectGuideSearchValue(search, activatePoints,
                            "comboBoxChanged");
                }
            }
        });
    }

    private Optional<JList<?>> comboPopupList(
            final JComboBox<?> combo) {
        final Object accessiblePopup = combo.getUI()
                .getAccessibleChild(combo, 0);
        if (accessiblePopup instanceof ComboPopup popup) {
            return Optional.of(popup.getList());
        }
        return Optional.empty();
    }

    private void commitPopupGuideSelection(
            final JComboBox<String> search,
            final boolean activatePoints) {
        if (search.getSelectedItem() == null) {
            return;
        }
        synchronizeGuideEditorSelection(search,
                new ItemEvent(search,
                        ItemEvent.ITEM_STATE_CHANGED,
                        search.getSelectedItem(),
                        ItemEvent.SELECTED));
        selectGuideSearchValue(search, activatePoints,
                "comboBoxChanged");
    }

    /**
     * Active-side selection is display focus, not a draft reset. Border keeps
     * both per-side records and swaps the requested side into the primary
     * editor. A single Structure request cannot be hidden behind another
     * side, so the reviewer must explicitly Apply, Cancel, or Skip it first.
     */
    private void activateAtlasSide(
            final ManualHemisphereWarp2D.AtlasSide requestedSide) {
        final StructureAdjustmentDraft structureDraft = latestModel == null
                ? null : latestModel.structureAdjustment().draft()
                        .orElse(null);
        if (workflowStage == ReviewWorkflowStage.STRUCTURE
                && structureDraft != null
                && structureDraft.atlasSide() != requestedSide) {
            final boolean previousUpdating = updating;
            updating = true;
            try {
                setActiveAtlasSideSelection(structureDraft.atlasSide());
                canvas.setActiveHemisphereSide(structureDraft.atlasSide());
            } finally {
                updating = previousUpdating;
            }
            final String notice = "Apply, Cancel, or Skip the current "
                    + "Structure request before changing atlas side.";
            compactStatus.setText(ellipsize(notice, 92));
            compactStatus.setToolTipText(notice);
            return;
        }

        setActiveAtlasSideSelection(requestedSide);
        canvas.setActiveHemisphereSide(requestedSide);
        if (workflowStage == ReviewWorkflowStage.BORDER
                && latestModel != null
                && latestModel.boundaryWarp().active()
                && latestModel.boundaryWarp().drafts().stream().anyMatch(
                        draft -> draft.targetSide() == requestedSide)
                && latestModel.boundaryWarp().draft().stream().noneMatch(
                        draft -> draft.targetSide() == requestedSide)) {
            runCanvasEdit("Border side not activated", () ->
                    controller.activateBoundaryWarpSide(requestedSide));
        }
        updateHandleButtonLabels();
    }

    private ManualHemisphereWarp2D.AtlasSide activeWarpSide() {
        return activeAtlasRight.isSelected()
                ? ManualHemisphereWarp2D.AtlasSide.RIGHT
                : ManualHemisphereWarp2D.AtlasSide.LEFT;
    }

    private void setActiveAtlasSideSelection(
            final ManualHemisphereWarp2D.AtlasSide side) {
        final boolean left = side
                == ManualHemisphereWarp2D.AtlasSide.LEFT;
        activeAtlasLeft.setSelected(left);
        activeAtlasRight.setSelected(!left);
    }

    private void replaceSelectedStructureControls() {
        try {
            final int count = selectedStructureControlDensity();
            final var identifiers = controller.replaceSelectedStructureControls(
                    count, activeWarpSide());
            activatePointsTool();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Created an editable " + identifiers.size()
                    + "-vertex ROI outline. Drag any cyan square or use ROI thickness and "
                    + "Blade gap, then Calculate structure preview. Nothing "
                    + "is installed until Apply structure changes."));
        } catch (final RuntimeException error) {
            showError("Structure controls not replaced", messageOf(error));
        }
    }

    private void updateStructureSliders() {
        runCanvasEdit("Structure sliders not updated", () ->
                controller.setStructureAdjustmentSliders(
                        activeWarpSide(), structureRoiSize.getValue(),
                        structureBladeGap.getValue()));
    }

    private void clearSelectedStructureControls() {
        try {
            pendingManualWarpMoveRevision = controller.state()
                    .contentRevision();
            controller.clearSelectedStructureControls(activeWarpSide());
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Clearing only the selected structure's controls. Other "
                    + "structures, border/interior controls, and the opposite "
                    + "atlas side remain unchanged."));
        } catch (final RuntimeException error) {
            pendingManualWarpMoveRevision = -1;
            showError("Selected structure not cleared", messageOf(error));
        }
    }

    private void replaceInteriorGridControls() {
        try {
            final int count = selectedGridControlDensity();
            controller.replaceInteriorGridControlsForSupportedSides(count);
            activateLocalPointsMode();
            if (latestModel != null) {
                updateInteriorDotStatus(latestModel);
            }
        } catch (final RuntimeException error) {
            final String message = messageOf(error);
            if (message.contains("too narrow")
                    || message.contains("safely interior")) {
                final String friendly = "One supported atlas side does not "
                        + "overlap enough reviewed tissue. Reposition the "
                        + "atlas or edit the tissue crop.";
                interiorDotStatus.setText(ellipsize(friendly, 92));
                interiorDotStatus.setToolTipText(friendly);
                errorStatus.setText(friendly);
            } else {
                showError("Interior controls not replaced", message);
            }
        }
    }

    private void toggleInteriorPointPlacement() {
        if (canvas.manualWarpPointPlacementArmed()) {
            canvas.cancelCurrentInteraction();
            return;
        }
        armInteriorPoint();
    }

    private void armInteriorPoint() {
        try {
            activateLocalPointsMode();
            canvas.armManualWarpPointPlacement();
            addInteriorPoint.setText("Cancel add");
            setInteriorActionStatus(
                    "Add one Interior dot: click inside a supported atlas side. Escape cancels.");
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Add-one armed. Click inside a supported atlas side; "
                    + "Escape cancels without creating a revision."));
        } catch (final RuntimeException error) {
            addInteriorPoint.setText("Add dot");
            showError("Interior point not armed", messageOf(error));
        }
    }

    /**
     * Window-wide Escape target; cancellation is display-only and auditable.
     *
     * @return true only when the review canvas owned an interaction to cancel
     */
    boolean cancelCanvasInteraction() {
        final boolean addOneWasArmed =
                canvas.manualWarpPointPlacementArmed();
        final boolean canceled = canvas.cancelCurrentInteraction();
        if (!canceled) {
            return false;
        }
        if (addOneWasArmed) {
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Add-one canceled. No control or review revision was created."));
        }
        return true;
    }

    private void addManualWarpPoint(final Point2D point) {
        try {
            final ManualHemisphereWarp2D.AtlasSide side =
                    controller.interiorSideAt(point);
            activateAtlasSide(side);
            final String identifier = controller.addManualWarpControl(
                    side, point);
            setInteriorActionStatus("Adding " + side.name().toLowerCase(
                    Locale.ROOT) + " Interior dot " + identifier
                    + "; checking the full warp. The installed geometry stays active until the check finishes.");
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Adding " + side.name().toLowerCase(Locale.ROOT)
                    + " Interior dot " + identifier
                    + "; checking the full warp."));
        } catch (final RuntimeException error) {
            final String notice = "No dot added. " + messageOf(error)
                    + " Click inside one supported side, away from the seam or outer edge, then try again.";
            setInteriorActionStatus(notice);
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(notice));
        }
    }

    private void updateHandleButtonLabels() {
        final int structureCount = selectedStructureControlDensity();
        seedAtlasLeftHandles.setText(
                "Create " + structureCount + "-point ROI outline");
        updateInteriorDots.setToolTipText(
                "Replace the regular interior grid with "
                        + selectedGridControlDensity()
                        + " dots on each supported side");
    }

    private int selectedStructureControlDensity() {
        return Objects.requireNonNull(
                (Integer) structureControlDensity.getSelectedItem());
    }

    private int selectedGridControlDensity() {
        return Objects.requireNonNull(
                (Integer) interiorDotDensity.getSelectedItem());
    }

    private int selectedBoundaryDensity() {
        return Objects.requireNonNull(
                (Integer) boundaryControlDensity.getSelectedItem());
    }

    private void updateBoundaryWarpButtonLabel() {
        resuggestBoundaryWarpPairs.setText(
                "Snap & apply now");
        compactMeasured(resuggestBoundaryWarpPairs);
    }

    /** Start the chosen slide crop once its atlas plane is available. Explicit navigation takes precedence. */
    public void previewBorderForNewSection() {
        newSectionBorderPending = true;
        startNewSectionBorderIfReady();
    }

    private void startNewSectionBorderIfReady() {
        if (!newSectionBorderPending || controller.isClosed() || latestModel == null || controller.setupFitRunning()
                || latestModel.atlasPlaneLoading() || latestModel.atlasPlane().isEmpty()) return;
        newSectionBorderPending = false;
        if (latestModel.atlasPlaneError().isPresent() || latestModel.reviewState().content().reviewedTissueSupport().isEmpty()) return;
        if (manualRegionMode || !latestModel.orientation().confirmed() || latestModel.accepted()) return;
        // Full is also the initial selector value when intake cannot infer the shape.
        if (latestModel.needsSectionShapeChoice()) {
            newSectionNeedsShapeReview = true;
            setWorkflowStage(ReviewWorkflowStage.SETUP_AND_PLANE, false);
            SwingUtilities.invokeLater(() -> sectionMode.scrollRectToVisible(
                    new Rectangle(0, 0, sectionMode.getWidth(), sectionMode.getHeight())));
            return;
        }
        if (latestModel.reviewState().content().reviewSectionMode() == ReviewSectionMode.HALF
                && suggestedHalfFitSide(latestModel).isEmpty()) return;
        if (latestModel.reviewState().content().workflowMode() == ReviewWorkflowMode.AUTOMATIC_REVIEW) {
            controller.enterManualRefinement();
        }
        setWorkflowStage(ReviewWorkflowStage.BORDER);
    }

    private void setWorkflowStage(final ReviewWorkflowStage requestedStage) {
        newSectionBorderPending = false;
        if (requestedStage != ReviewWorkflowStage.SETUP_AND_PLANE) newSectionNeedsShapeReview = false;
        setWorkflowStage(requestedStage, true);
    }

    private void updateWorkflowStepButtons(final boolean manual,
            final boolean calculationRunning) {
        final ReviewWorkflowStage displayedStage = manual
                ? workflowStage : ReviewWorkflowStage.ACCEPT_EXPORT;
        final boolean matchingBlocked = latestModel != null
                && (latestModel.reviewState().content().hemisphereWarp().isPresent()
                        || latestModel.reviewState().content().localWarp().isPresent());
        final boolean aligning = displayedStage.index() <= ReviewWorkflowStage.INTERIOR.index();
        alignWorkflowButton.setText(aligning ? "Align (current)" : "Align");
        alignWorkflowButton.setEnabled(manual);
        alignStepRail.setVisible(aligning);
        for (int index = 0; index < workflowStepButtons.length; index++) {
            final ReviewWorkflowStage stage = ReviewWorkflowStage.at(index);
            final JButton step = workflowStepButtons[index];
            final boolean current = stage == displayedStage;
            step.setText(stage.label() + (current ? " (current)" : ""));
            step.setSelected(current);
            step.setToolTipText(current ? "Current workflow step"
                    : "Open " + stage.label());
            step.getAccessibleContext().setAccessibleDescription(
                    current ? "Current workflow step" : "Open this workflow step");
            compactMeasured(step);
            step.setEnabled(manual
                    && !(stage == ReviewWorkflowStage.MATCH && matchingBlocked));
        }
    }

    private void setWorkflowStage(final ReviewWorkflowStage requestedStage,
            final boolean activateStage) {
        // Navigation never installs alignment geometry. Border may prepare a
        // preview; only explicit Interior entry seeds missing dots.
        final ReviewWorkflowStage checked = Objects.requireNonNull(
                requestedStage, "requestedStage");
        final boolean enteringInterior = activateStage
                && workflowStage != checked
                && checked == ReviewWorkflowStage.INTERIOR;
        final boolean enteringBorder = activateStage
                && workflowStage != checked
                && checked == ReviewWorkflowStage.BORDER;
        // A visible combo selection must become review content before any
        // mode-dependent matching, placement, or warp stage is activated.
        if (activateStage) commitVisuallyRetainedSectionModeSelection();
        if (exportInspectorVisible
                && checked != ReviewWorkflowStage.ACCEPT_EXPORT) {
            showAlignmentInspector();
        }
        if (workflowStage == ReviewWorkflowStage.INTERIOR
                && checked != workflowStage
                && controller.manualWarpCalculationRunning()) {
            controller.cancelManualWarpCalculation();
        }
        if (activateStage && workflowStage != checked) {
            canvas.cancelTransientGesture();
            if (workflowStage == ReviewWorkflowStage.BORDER) controller.pauseBoundaryWarpCalculation();
        }
        if (workflowStage != checked) {
            stageDotSelections.put(workflowStage, canvas.selectedDotIds());
            stageSelectionModes.put(workflowStage, selectDotsTool.isSelected());
            selectDotsTool.setSelected(false); inspectRegionsTool.setSelected(false);
            canvas.setBoxSelectionEnabled(false); canvas.setRegionInspectionEnabled(false);
        }
        workflowStage = checked;
        refreshWorkflowNotice();
        updateContextUndo();
        canvas.setSectionOutlineDraftVisible(checked == ReviewWorkflowStage.SETUP_AND_PLANE);
        if (checked != ReviewWorkflowStage.SETUP_AND_PLANE) {
            canvas.setTissueSupportEditing(false);
            editTissueCrop.setSelected(false);
            editSectionOutline.setText("Edit outline");
        }
        selectDotsTool.setEnabled(!controller.manualWarpCalculationRunning()
                && !controller.boundaryWarpState().loading()
                && (checked == ReviewWorkflowStage.BORDER || checked == ReviewWorkflowStage.INTERIOR
                || checked == ReviewWorkflowStage.STRUCTURE));
        final boolean interiorStage =
                workflowStage == ReviewWorkflowStage.INTERIOR;
        // Setup, Interior and Draw ROIs already have a dedicated forward action.
        toolbarNext.setVisible(false);
        toolbarSkip.setVisible(false);
        applyInteriorStage.setVisible(false);
        if (workflowStage != ReviewWorkflowStage.STRUCTURE) {
            previewExportedRoi.setSelected(false);
            previewExportedRoi.setEnabled(false);
            canvas.setExportedRoiPreviewVisible(false);
        }
        panTool.setSelected(false);
        stageInspectorCards.show(stageInspector,
                workflowStage.cardKey());
        updateWorkflowStepButtons(latestModel == null
                        || latestModel.reviewState().content().workflowMode().permitsManualEdits(),
                controller.manualWarpCalculationRunning() || controller.setupFitRunning());
        toolbarBack.setEnabled(workflowStage.index() > 0
                || exportInspectorVisible);
        toolbarNext.setEnabled(
                workflowStage != ReviewWorkflowStage.ACCEPT_EXPORT
                        && !exportInspectorVisible);
        toolbarSkip.setEnabled(
                workflowStage != ReviewWorkflowStage.SETUP_AND_PLANE
                        && workflowStage
                                != ReviewWorkflowStage.ACCEPT_EXPORT
                        && !exportInspectorVisible);
        updateStageSkipLabel();
        canvas.setSingleTissuePane(
                workflowStage != ReviewWorkflowStage.MATCH);
        if (enteringBorder) canvas.fitTissueView();
        canvas.setBoundaryFitEditingEnabled(
                workflowStage == ReviewWorkflowStage.MATCH);
        canvas.setBoundaryWarpPreviewVisible(
                workflowStage == ReviewWorkflowStage.BORDER);
        canvas.setStructureEditingEnabled(false);
        canvas.setManualWarpEditingEnabled(
                workflowStage == ReviewWorkflowStage.INTERIOR);
        manualRoiEditor.setActive(
                workflowStage == ReviewWorkflowStage.STRUCTURE);
        canvas.setManualRoiVisible(true);

        if (activateStage) switch (workflowStage) {
            case SETUP_AND_PLANE -> activatePlacementForStage();
            case MATCH -> activateMatchingForStage();
            case BORDER -> activateBorderForStage();
            case INTERIOR -> {
                activateInteriorForStage();
                if (enteringInterior) {
                    runCanvasEdit("Interior setup not started", () ->
                            controller.startLocalWarpWithDefaultGridIfNeeded());
                }
            }
            case STRUCTURE -> activateStructureForStage();
            case ACCEPT_EXPORT -> {
                activateInteriorForStage();
                if (latestModel != null) {
                    compactStatus.setText(compactStatusText(latestModel));
                    compactStatus.setToolTipText(compactStatusText(latestModel));
                }
            }
        }
        final boolean retainedSelectionMode = stageSelectionModes.getOrDefault(checked, false);
        selectDotsTool.setSelected(retainedSelectionMode);
        canvas.setBoxSelectionEnabled(retainedSelectionMode);
        canvas.restoreSelectedDotIds(stageDotSelections.getOrDefault(checked, java.util.Set.of()));
        if (checked == ReviewWorkflowStage.SETUP_AND_PLANE && canvas.tissueSupportTracing()) {
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            updateTissueCropDrawControls(canvas.tissueSupportTracePoints().size());
        }
        if ((workflowStage == ReviewWorkflowStage.BORDER
                || workflowStage == ReviewWorkflowStage.INTERIOR) && latestModel != null) {
            final String notice = compactStatusText(latestModel);
            compactStatus.setText(notice);
            compactStatus.setToolTipText(notice);
        }
        if (latestModel != null) {
            updateToolSensitiveActionEnablement(latestModel);
        }
        if (latestModel != null) {
            final boolean transientEditing =
                    workflowStage == ReviewWorkflowStage.MATCH
                            && latestModel.boundaryFit().active()
                    || workflowStage == ReviewWorkflowStage.BORDER
                            && latestModel.boundaryWarp().active();
            toolbarAccept.setEnabled((!latestModel.accepted()
                    || exportPanel != null) && !transientEditing);
            accept.setEnabled(!latestModel.accepted()
                    && !transientEditing);
        }
        updateStagePrimary(); updateReviewStates();
        updateBoundaryFitPanelVisibility();
        stageInspector.revalidate();
        stageInspector.repaint();
    }

    private void updateToolSensitiveActionEnablement(
            final ReviewViewModel model) {
        final boolean manual = model.reviewState().content()
                .workflowMode().permitsManualEdits();
        final var content = model.reviewState().content();
        final boolean anyWarp = content.localWarp().isPresent()
                || content.hemisphereWarp().isPresent()
                || !content.manualSidePlacement().isIdentity();
        final boolean sideHandlesReady = manual
                && model.orientation().confirmed()
                && model.selectedAtlasContour()
                .map(SelectedAtlasContour::isPresent).orElse(false);
        final boolean sideMeshReady = manual
                && model.orientation().confirmed();
        final boolean hemisphereWarp = model.reviewState().content()
                .hemisphereWarp().isPresent();
        final boolean pointsSelected = pointsTool.isSelected();
        seedAtlasLeftHandles.setEnabled(sideHandlesReady && pointsSelected);
        clearSelectedStructure.setEnabled(sideHandlesReady && pointsSelected
                && hemisphereWarp && !model.structureAdjustment().active());
        final boolean calculationRunning =
                controller.manualWarpCalculationRunning();
        updateInteriorDots.setEnabled(sideMeshReady && pointsSelected
                && !calculationRunning);
        addInteriorPoint.setEnabled(manual && hemisphereWarp
                && pointsSelected && !calculationRunning);
        toolbarClearWarp.setEnabled(manual && anyWarp
                && workflowStage == ReviewWorkflowStage.SETUP_AND_PLANE);
        updateInteriorPinButtons();
    }

    private void updateInteriorPinButtons() {
        final var warp =
                latestModel == null
                        ? java.util.Optional.<ManualHemisphereWarp2D>empty()
                        : latestModel.reviewState().content().hemisphereWarp();
        final var id = canvas.selectedManualWarpControlId();
        final boolean advancedInteriorActive = workflowStage
                == ReviewWorkflowStage.INTERIOR
                && advancedInteriorDisclosure.isSelected()
                && canvas.interactionTool()
                        == ReviewCanvas.InteractionTool.POINTS
                && !controller.manualWarpCalculationRunning();
        final var control =
                warp.stream()
                        .flatMap(w -> w.controls().stream())
                        .filter(
                                c ->
                                        id.filter(c.id()::equals).isPresent()
                                                && isInteriorPointControl(c))
                        .findFirst();
        pinInteriorPoint.setEnabled(
                advancedInteriorActive && control.isPresent()
                        && !warp.orElseThrow().anchored(
                                control.orElseThrow().id()));
        releaseInteriorPoint.setEnabled(
                advancedInteriorActive && control.isPresent()
                        && warp.orElseThrow().anchored(
                                control.orElseThrow().id()));
    }

    private void activateMatchingForStage() {
        if (latestModel == null) {
            return;
        }
        if (latestModel.boundaryFit().active()) {
            resumeBoundaryFitInteraction();
            return;
        }
        final boolean hasWarp = latestModel.reviewState().content()
                .hemisphereWarp().isPresent()
                || latestModel.reviewState().content().localWarp().isPresent();
        if (hasWarp) {
            pointsTool.setSelected(true);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            canvas.setManualWarpEditingEnabled(false);
            compactStatus.setText(
                    "Applied warp retained. Clear warp or Undo local changes before coarse matching");
            return;
        }
        transformTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
        compactStatus.setText(
                "Match is optional — start matching or keep the Setup placement");
    }

    private void activatePlacementForStage() {
        final boolean hasWarp = latestModel != null
                && (latestModel.reviewState().content().hemisphereWarp()
                        .isPresent()
                || latestModel.reviewState().content().localWarp()
                        .isPresent());
        if (hasWarp) {
            pointsTool.setSelected(true);
            canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
            canvas.setManualWarpEditingEnabled(false);
            compactStatus.setText(
                    "Applied warp retained. Clear warp or Undo local changes before coarse placement");
            return;
        }
        transformTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
        final String notice = latestModel == null
                ? "Place atlas — drag body • resize handles • Shift keeps "
                        + "proportions • rotate • Points starts local warp"
                : compactStatusText(latestModel);
        compactStatus.setText(notice);
        compactStatus.setToolTipText(notice);
    }

    private void activateBorderForStage() {
        borderTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.BORDER);
        startBoundaryWarpDraft();
    }

    private void startBoundaryFitDraft() {
        runCanvasEdit("Border matching not started", () ->
                controller.startBoundaryFitMatching(
                        boundaryFitSeparateAxes.isSelected()
                                ? BoundaryFitModel.ORTHOGONAL_XY
                                : BoundaryFitModel.SIMILARITY,
                        activeWarpSide()));
    }

    private void resumeBoundaryFitInteraction() {
        transformTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.TRANSFORM);
        canvas.requestFocusInWindow();
    }

    private void skipBoundaryFitStage() {
        if (latestModel != null && latestModel.boundaryFit().active()) {
            controller.cancelBoundaryFit();
        }
        setWorkflowStage(ReviewWorkflowStage.BORDER);
        final String notice =
                "Match skipped — current Setup placement retained";
        compactStatus.setText(notice);
        compactStatus.setToolTipText(notice);
    }

    private void startBoundaryWarpDraft() {
        runCanvasEdit("Could not edit border points",
                () -> controller.previewBoundaryWarpOnEntry(
                        activeWarpSide(), selectedBoundaryDensity(),
                        includeOppositeHalfRemnant.isSelected()));
    }

    private void resumeBoundaryWarpInteraction() {
        borderTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.BORDER);
        canvas.requestFocusInWindow();
    }

    private void skipBoundaryWarpStage() {
        if (controller.boundaryWarpState().loading()) return;
        if (latestModel != null && latestModel.boundaryWarp().active()) {
            controller.discardBoundaryWarpDraft();
        }
        setWorkflowStage(ReviewWorkflowStage.INTERIOR);
        if (latestModel != null) {
            final String status = compactStatusText(latestModel);
            compactStatus.setText(status);
            compactStatus.setToolTipText(status);
        }
    }

    private void skipInteriorStage() {
        canvas.cancelTransientGesture();
        setWorkflowStage(ReviewWorkflowStage.STRUCTURE);
        final String notice =
                "Interior skipped — installed placement and warp retained";
        compactStatus.setText(notice);
        compactStatus.setToolTipText(notice);
    }

    private void skipStructureStage() {
        manualRoiEditor.discardTransientDrawing();
        setWorkflowStage(ReviewWorkflowStage.ACCEPT_EXPORT);
        final String notice =
                "Draw ROIs skipped — finished named ROIs retained; unfinished polygon discarded";
        compactStatus.setText(notice);
        compactStatus.setToolTipText(notice);
    }

    private void skipCurrentWorkflowStage() {
        switch (workflowStage) {
            case MATCH -> skipBoundaryFitStage();
            case BORDER -> skipBoundaryWarpStage();
            case INTERIOR -> skipInteriorStage();
            case STRUCTURE -> skipStructureStage();
            case SETUP_AND_PLANE, ACCEPT_EXPORT -> {
                // No optional stage to discard here.
            }
        }
    }

    private AbstractButton primaryDelegate() {
        return switch (workflowStage) {
            case SETUP_AND_PLANE, STRUCTURE -> toolbarNext;
            case MATCH -> latestModel != null && latestModel.boundaryFit().active() ? applyBoundaryFit : suggestBoundaryFit;
            case BORDER -> latestModel != null && latestModel.reviewState().content().hasStackedPieceFit()
                    ? skipBoundaryWarpStage : latestModel != null && latestModel.boundaryWarp().completePreview() ? applyBoundaryWarp
                    : latestModel != null && latestModel.boundaryWarp().active() ? calculateBoundaryWarp : suggestBoundaryWarpPairs;
            case INTERIOR -> applyInteriorStage;
            case ACCEPT_EXPORT -> null;
        };
    }

    private void updateStagePrimary() {
        if (controller.isClosed()) return;
        final AbstractButton delegate = primaryDelegate();
        final boolean exportReady = manualRoiEditor.exportReady();
        stagePrimary.setText(workflowStage == ReviewWorkflowStage.SETUP_AND_PLANE ? "Continue to Border"
                : workflowStage == ReviewWorkflowStage.STRUCTURE ? "Review ROIs"
                : workflowStage == ReviewWorkflowStage.ACCEPT_EXPORT ? "Export ROIs…" : delegate.getText());
        stagePrimary.setEnabled(!displayGeometryBlocked && (delegate == null ? exportReady : delegate.isEnabled()));
        stagePrimary.setToolTipText(stagePrimary.isEnabled() ? "Primary action for this stage"
                : displayGeometryBlocked ? "Return to the registration plane and wait for its preview"
                : delegate == null ? "Finish and select at least one ROI before exporting"
                : delegate.getToolTipText() == null ? "Complete the required edits or preview for this stage first" : delegate.getToolTipText());
        compactMeasured(stagePrimary);
    }

    private void stagePrimaryAction() {
        final AbstractButton delegate = primaryDelegate();
        if (delegate == null) manualRoiEditor.exportSelected(this);
        else delegate.doClick();
    }

    private void updateReviewStates() {
        if (controller.isClosed()) return;
        overlayLegend.setText("<html><font color='" + colorHex(canvas.dimRegionColor()) + "'>■</font> Atlas · "
                + "<font color='#00aabb'>■</font> Crop · <font color='" + colorHex(canvas.selectedRegionColor())
                + "'>■</font> Guide · ROIs: numbered colors · Holes: red</html>");
        final var snapshot = manualRoiSession.snapshot();
        final String exported = lastExport == null ? "not exported" : controller.isExportCurrent(lastExport.context())
                ? "current" : "completed · review edits since export";
        reviewStates.setText("Alignment: " + (controller.isAccepted() ? "accepted" : "needs acceptance")
                + "   |   ROIs: " + snapshot.exportableRois().size() + " ready / " + snapshot.rois().size() + " total"
                + "   |   Export: " + exported);
        reviewStates.setToolTipText("Alignment acceptance is separate from independent manual ROI completion. "
                + (lastExport == null ? "No export has completed in this open review." : "Last export: " + lastExport.directory()));
    }

    private void updateStageSkipLabel() {
        toolbarSkip.setText(switch (workflowStage) {
            case MATCH -> "Skip Match";
            case BORDER -> "Skip changes & continue";
            case INTERIOR -> "Skip Interior";
            case STRUCTURE -> "Skip Draw ROIs";
            case SETUP_AND_PLANE, ACCEPT_EXPORT -> "Skip step";
        });
        compactMeasured(toolbarSkip);
    }

    private void activateInteriorForStage() {
        closeAdvancedInterior();
        activateLocalPointsMode();
    }

    private void setAdvancedInteriorExpanded(final boolean expanded) {
        advancedInteriorDisclosure.setSelected(expanded);
        advancedInteriorDisclosure.setText(expanded
                ? "Hide advanced" : "Advanced…");
        advancedInteriorControls.setVisible(expanded);
        if (!expanded) {
            activateLocalPointsMode();
        }
        updateInteriorPinButtons();
        advancedInteriorControls.revalidate();
        advancedInteriorControls.repaint();
    }

    private void closeAdvancedInterior() {
        advancedInteriorDisclosure.setSelected(false);
        advancedInteriorDisclosure.setText("Advanced…");
        advancedInteriorControls.setVisible(false);
        advancedPointEditing.setSelected(false);
        advancedPointEditing.setText("Advanced point editing…");
        if (advancedPointForm != null) {
            advancedPointForm.setVisible(false);
        }
        activateLocalPointsMode();
    }

    private void activateLocalPointsMode() {
        panTool.setSelected(false);
        transformTool.setSelected(false);
        pointsTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
        canvas.setSingleTissuePane(true);
        if (workflowStage == ReviewWorkflowStage.INTERIOR) {
            canvas.setManualWarpEditingEnabled(true);
        }
        if (landmarkControls != null) {
            landmarkControls.setVisible(false);
        }
        updateInteriorPinButtons();
        if (advancedInteriorControls != null) {
            advancedInteriorControls.revalidate();
        }
    }

    private void activateLandmarkMode() {
        if (controller.manualWarpCalculationRunning()) {
            setInteriorActionStatus(
                    "Landmark editing is unavailable while the Interior calculation is running. Cancel the calculation to keep editing.");
            return;
        }
        panTool.setSelected(false);
        transformTool.setSelected(false);
        pointsTool.setSelected(false);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.LANDMARKS);
        canvas.setSingleTissuePane(false);
        canvas.setManualWarpEditingEnabled(true);
        landmarkControls.setVisible(true);
        updateInteriorPinButtons();
        advancedInteriorControls.revalidate();
    }

    private void activateStructureForStage() {
        pointsTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
        manualRoiEditor.setActive(true);
        compactStatus.setText(
                "Draw exact named export ROIs — no Structure solver required");
        compactStatus.setToolTipText(
                "Manual polygons are stored in original source coordinates and remain fixed across plane and alignment changes.");
    }

    private void resuggestBoundaryControls() {
        try {
            final boolean manual = controller.state().content().reviewedTissueSupport()
                    .filter(org.atlasalign.application.ReviewedTissueSupport::manuallyEdited).isPresent();
            if (manual && JOptionPane.showConfirmDialog(this,
                    "Replace your manually edited section outline with an automatic suggestion?\nAlignment Undo restores the current outline.",
                    "Replace manual outline", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            controller.resuggestTissueSupport(manual);
            activatePointsTool();
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Re-suggested the editable tissue crop from copied-image contrast."));
        } catch (final RuntimeException error) {
            showError("Tissue crop not re-suggested", messageOf(error));
        }
    }

    private void startTissueCropDrawing() {
        editTissueCrop.setSelected(false);
        canvas.setTissueSupportEditing(false);
        pointsTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
        canvas.startTissueSupportTrace("Freehand".equals(sectionOutlineMode.getSelectedItem()));
        compactStatus.setText("Draw section outline — shaded tissue is included; Finish outline to apply.");
    }

    private void finishTissueCropDrawing() {
        final java.util.List<Point2D> points =
                canvas.tissueSupportTracePoints();
        if (points.size() < org.atlasalign.application
                .ReviewedTissueSupport.MINIMUM_CONTROLS_PER_COMPONENT) {
            showError("Tissue crop not drawn",
                    "Draw at least four boundary points before finishing.");
            return;
        }
        try {
            final var capturedDraft = canvas.sectionOutlineDraft();
            compactStatus.setText("Checking section outline… draft kept until validation succeeds.");
            controller.replaceTissueSupportWithTrace(points, () -> {
                if (canvas.sectionOutlineDraft().equals(capturedDraft)) canvas.cancelTissueSupportTrace();
                compactStatus.setText("Section outline applied — Alignment Undo restores the previous outline.");
            });
        } catch (final RuntimeException error) {
            showError("Tissue crop not drawn", messageOf(error));
        }
    }

    private void cancelTissueCropDrawing() {
        canvas.cancelTissueSupportTrace();
        compactStatus.setText("Crop drawing cancelled — review unchanged");
    }

    private void updateTissueCropDrawControls(final int pointCount) {
        final boolean tracing = canvas.tissueSupportTracing();
        finishTissueCrop.setEnabled(tracing
                && pointCount >= org.atlasalign.application
                        .ReviewedTissueSupport
                        .MINIMUM_CONTROLS_PER_COMPONENT);
        cancelTissueCropDraw.setEnabled(tracing);
        undoSectionOutline.setEnabled(tracing && pointCount > 0);
        final String message = tracing
                ? pointCount + " polygon point"
                        + (pointCount == 1 ? "" : "s")
                        + (canvas.sectionOutlineDraft().freehand() ? " — drag to extend; Finish to apply" : " — click to extend; Finish to apply")
                : "Outline guides alignment; ROIs define exports.";
        tissueCropDrawStatus.setText(ellipsize(message, 42));
        tissueCropDrawStatus.setToolTipText(message);
    }

    private void updateInteriorDotStatus(final ReviewViewModel model) {
        final String status = interiorDotStatusText(model);
        setWrappedLabelText(interiorDotStatus, wrappedHtml(status));
        interiorDotStatus.setToolTipText(status);
    }

    private void updateInteriorCalculationControls(
            final boolean manual) {
        final boolean running = controller.manualWarpCalculationRunning();
        final boolean interior = workflowStage
                == ReviewWorkflowStage.INTERIOR;
        cancelInteriorCalculation.setVisible(interior && running);
        cancelInteriorCalculation.setEnabled(interior && running);
        addInteriorPoint.setEnabled(manual && !running
                && pointsTool.isSelected()
                && latestModel != null
                && latestModel.reviewState().content().hemisphereWarp()
                        .isPresent());
        addInteriorPoint.setText(canvas.manualWarpPointPlacementArmed()
                ? "Cancel add" : "Add dot");
        updateInteriorDots.setEnabled(manual && !running
                && pointsTool.isSelected()
                && latestModel != null
                && latestModel.orientation().confirmed());
        interiorDotDensity.setEnabled(manual && !running
                && pointsTool.isSelected());
        if (landmarksMode != null) {
            landmarksMode.setEnabled(manual && !running);
        }
        if (landmarkControls != null && running) {
            // Render restores general enablement before applying the per-action
            // fit gates. Never override those gates with an enable-all here.
            setEnabledRecursively(landmarkControls, false);
        }
        applyInteriorStage.setEnabled(manual && !running);
        skipInteriorStage.setEnabled(manual && !running);
        if (interior && running) {
            setInteriorActionStatus(
                    "Calculating the Interior warp. Existing installed geometry stays active until it finishes.");
        }
        stageInspector.revalidate();
        stageInspector.repaint();
    }

    private void setInteriorActionStatus(final String message) {
        setWrappedLabelText(interiorActionStatus,
                wrappedHtml(Objects.requireNonNull(message, "message")));
        interiorActionStatus.setToolTipText(message);
    }

    private String interiorDotStatusText(final ReviewViewModel model) {
        final var content = model.reviewState().content();
        final var warp = content.hemisphereWarp().orElse(null);
        final long leftCount = warp == null ? 0 : warp.controls().stream()
                .filter(control -> control.atlasSide()
                        == ManualHemisphereWarp2D.AtlasSide.LEFT)
                .filter(SwingReviewPanel::isInteriorPointControl)
                .count();
        final long rightCount = warp == null ? 0 : warp.controls().stream()
                .filter(control -> control.atlasSide()
                        == ManualHemisphereWarp2D.AtlasSide.RIGHT)
                .filter(SwingReviewPanel::isInteriorPointControl)
                .count();
        final boolean appliedBorder = hasAppliedBorder(model);
        final String outlineStatus = outerBorderLocked(model)
                ? appliedBorder ? "Outer border locked"
                        : "Current outer outline locked (Border not applied)"
                : "Outer outline not locked";
        return "Interior dots — left " + leftCount + " • right "
                + rightCount + " • " + outlineStatus;
    }

    private static boolean isInteriorPointControl(
            final org.atlasalign.application.manual.ManualWarpControl control) {
        return control.origin() == ManualWarpControlOrigin
                        .REGULAR_INTERIOR_GRID
                || control.origin() == ManualWarpControlOrigin
                        .USER_PLACED_INTERIOR;
    }

    private String compactStatusText(final ReviewViewModel model) {
        if (model.atlasPlaneError().isPresent()) {
            return "Atlas overlay unavailable — "
                    + model.atlasPlaneError().orElseThrow();
        }
        if (workflowStage == ReviewWorkflowStage.BORDER
                && model.boundaryWarp().loading()) {
            return "Checking manual outer-border pairs…";
        }
        if (workflowStage == ReviewWorkflowStage.BORDER
                && model.boundaryWarp().previewFailed()) {
            final String failedSides = boundaryFailureSideNames(
                    model.boundaryWarp());
            return "New border changes not applied"
                    + (failedSides.isBlank() ? "" : " — " + failedSides)
                    + "; current atlas stays visible. Adjust the affected dots and preview again.";
        }
        if (workflowStage == ReviewWorkflowStage.BORDER
                && model.boundaryWarp().draft().isPresent()) {
            final long included = model.boundaryWarp().drafts().stream()
                    .flatMap(request -> request.matches().stream())
                    .filter(BoundaryFitMatch::included).count();
            final String prefix = model.boundaryWarp().completePreview()
                    ? "Border preview — not installed • "
                    : "Border warp — ";
            return prefix + "click or drag atlas points to tissue • "
                    + included + " included across visible sides";
        }
        if (workflowStage == ReviewWorkflowStage.BORDER && hasAppliedBorder(model)) {
            return "Applied border retained — edit border points only if you want to change the fit";
        }
        if (workflowStage == ReviewWorkflowStage.BORDER) {
            return "Edit border points to prepare or resume the preview, or skip pending changes and continue";
        }
        if (workflowStage == ReviewWorkflowStage.MATCH
                && model.boundaryFit().active()) {
            return "Match — choose an atlas number, then the same tissue-border position";
        }
        if (workflowStage == ReviewWorkflowStage.INTERIOR) {
            return interiorDotStatusText(model);
        }
        if (workflowStage == ReviewWorkflowStage.ACCEPT_EXPORT) {
            return "Review & Export — check your named ROIs against the tissue before exporting";
        }
        if (workflowStage == ReviewWorkflowStage.STRUCTURE) {
            final var snapshot = manualRoiSession.snapshot();
            return "Draw ROIs — " + snapshot.rois().size()
                    + " named • " + snapshot.exportableRois().size()
                    + " finished and selected for exact export";
        }
        final var optional = model.reviewState().content().hemisphereWarp();
        if (optional.isEmpty()) {
            return "Place atlas — drag body • resize handles • Shift keeps proportions • rotate • Points starts local warp";
        }
        final ManualHemisphereWarp2D warp = optional.orElseThrow();
        return "Reviewer warp — left "
                + warp.manualControls(ManualHemisphereWarp2D.AtlasSide.LEFT)
                        .size()
                + " • right "
                + warp.manualControls(ManualHemisphereWarp2D.AtlasSide.RIGHT)
                        .size()
                + " • drag either side independently";
    }

    private void refreshManualRoiSummary() {
        refreshWorkflowNotice();
        if (latestModel == null
                || workflowStage != ReviewWorkflowStage.STRUCTURE) {
            return;
        }
        final String summary = compactStatusText(latestModel);
        compactStatus.setText(summary);
        compactStatus.setToolTipText(summary);
    }

    private void activatePointsTool() {
        panTool.setSelected(false);
        pointsTool.setSelected(true);
        canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
    }

    private void restoreWorkflowInteractionToolAfterPan() {
        switch (workflowStage) {
            case SETUP_AND_PLANE -> activatePlacementForStage();
            case MATCH -> {
                final boolean hasWarp = latestModel != null
                        && (latestModel.reviewState().content()
                                .hemisphereWarp().isPresent()
                        || latestModel.reviewState().content()
                                .localWarp().isPresent());
                if (hasWarp) {
                    pointsTool.setSelected(true);
                    canvas.setInteractionTool(
                            ReviewCanvas.InteractionTool.POINTS);
                } else {
                    transformTool.setSelected(true);
                    canvas.setInteractionTool(
                            ReviewCanvas.InteractionTool.TRANSFORM);
                }
            }
            case BORDER -> {
                borderTool.setSelected(true);
                canvas.setInteractionTool(
                        ReviewCanvas.InteractionTool.BORDER);
            }
            case INTERIOR, STRUCTURE, ACCEPT_EXPORT -> {
                pointsTool.setSelected(true);
                canvas.setInteractionTool(
                        ReviewCanvas.InteractionTool.POINTS);
            }
        }
    }

    private void synchronizeBrowserPreferences(final AtlasGuideBrowser source) {
        if (synchronizingBrowserPreferences || source == null) return;
        synchronizingBrowserPreferences = true;
        try {
            final var preferences = source.preferenceSnapshot();
            if (setupAtlasBrowser != source && setupAtlasBrowser != null) setupAtlasBrowser.restorePreferences(preferences);
            if (roiAtlasBrowser != source && roiAtlasBrowser != null) roiAtlasBrowser.restorePreferences(preferences);
        } finally { synchronizingBrowserPreferences = false; }
    }

    private void updateRegionBrowsers(final ReviewViewModel model) {
        if (setupAtlasBrowser == null || roiAtlasBrowser == null) return;
        final Integer id = model.selectedAtlasRegion().map(SelectedAtlasRegion::rootRegionId).orElse(null);
        setupAtlasBrowser.setSelectedRegionId(id); roiAtlasBrowser.setSelectedRegionId(id);
        final var plane = model.atlasPlaneLoading() ? null : model.atlasPlane().orElse(null);
        if (plane == browserPresencePlane) return;
        browserPresencePlane = plane;
        final long generation = ++browserPresenceGeneration;
        setupAtlasBrowser.setPlanePresentRegionIds(null); roiAtlasBrowser.setPlanePresentRegionIds(null);
        if (plane == null) return;
        java.util.concurrent.ForkJoinPool.commonPool().execute(() -> {
            final java.util.Set<Integer> ids = new java.util.HashSet<>();
            for (int label : plane.annotationId()) if (label > 0) ids.add(label);
            SwingUtilities.invokeLater(() -> {
                if (generation == browserPresenceGeneration && browserPresencePlane == plane) {
                    setupAtlasBrowser.setPlanePresentRegionIds(ids); roiAtlasBrowser.setPlanePresentRegionIds(ids);
                }
            });
        });
    }

    private void renderSelectedTarget(final ReviewViewModel model) {
        clearGuide.setEnabled(model.selectedAtlasRegion().isPresent()
                && !model.structureAdjustment().active());
        final boolean previousUpdating = updating;
        updating = true;
        try {
            if (model.selectedAtlasRegion().isEmpty()) {
                targetNone.setSelected(true);
                setGuideComboValue(setupGuideSearch, "All structures");
                setGuideComboValue(guideSearch, "All structures");
            } else if (model.selectedAtlasRegion().orElseThrow()
                    .acronym().equals("DG-sg")) {
                targetDgSg.setSelected(true);
            } else if (model.selectedAtlasRegion().orElseThrow()
                    .acronym().equals("cc")) {
                targetCc.setSelected(true);
            } else if (model.selectedAtlasRegion().orElseThrow()
                    .acronym().equals("HPF")) {
                targetHpf.setSelected(true);
            } else if (model.selectedAtlasRegion().orElseThrow()
                    .acronym().equals("VS")) {
                targetVs.setSelected(true);
            } else if (!model.selectedAtlasRegion().orElseThrow()
                    .acronym().equals("DG")) {
                targetNone.setSelected(true);
                otherGuideAcronym.setText(model.selectedAtlasRegion()
                        .orElseThrow().acronym());
            } else {
                targetDg.setSelected(true);
            }
            model.selectedAtlasRegion().ifPresent(region -> {
                final String display = region.acronym() + " — "
                        + region.name();
                setGuideComboValue(setupGuideSearch, display);
                setGuideComboValue(guideSearch, display);
            });
        } finally {
            updating = previousUpdating;
        }
        final String status = model.selectedAtlasRegion().map(region -> {
            if (model.atlasPlaneLoading()) {
                return "Selected " + region.displayName()
                        + "; waiting for the current verified atlas plane.";
            }
            final int count = model.selectedAtlasContour()
                    .map(SelectedAtlasContour::boundaryCount).orElse(0);
            if (count == 0) {
                return "Selected " + region.displayName()
                        + ", but it is not present on this atlas plane. "
                        + "Choose another level or clear the target.";
            }
            return "Selected " + region.displayName() + " (" + count
                    + " boundary pixels). Set N replaces the active side's guide group.";
        }).orElse(
                "No target selected; atlas points are unconstrained.");
        setWrappedLabelText(targetRegionStatus, wrappedHtml(status));
    }

    private static void setGuideComboValue(
            final JComboBox<String> combo,
            final String value) {
        if (!combo.isEditable()) {
            final int separator = value.indexOf(" — ");
            final String acronym = separator > 0
                    ? value.substring(0, separator).trim() : value;
            for (int index = 0; index < combo.getItemCount(); index++) {
                final String existing = combo.getItemAt(index);
                if (value.equals(existing)) {
                    combo.setSelectedIndex(index);
                    return;
                }
                if (existing.equals(acronym)
                        || existing.startsWith(acronym + " — ")) {
                    combo.removeItemAt(index);
                    combo.insertItemAt(value, index);
                    combo.setSelectedIndex(index);
                    return;
                }
            }
            combo.addItem(value);
        }
        combo.setSelectedItem(value);
        if (combo.isEditable()) {
            combo.getEditor().setItem(value);
        }
    }

    private void cancelAtlasPick() {
        canvas.cancelPendingAtlasPoint();
        setWrappedLabelText(landmarkCaptureStatus,
                wrappedHtml("Atlas pick cancelled."));
    }

    private void selectLandmark(final String identifier) {
        modelLandmark(identifier).ifPresentOrElse(landmark -> {
            landmarkId.setText(landmark.id());
            atlasX.setText(numberText(landmark.atlasPoint().x()));
            atlasY.setText(numberText(landmark.atlasPoint().y()));
            previewX.setText(numberText(landmark.previewPoint().x()));
            previewY.setText(numberText(landmark.previewPoint().y()));
            updating = true;
            try {
                landmarkFitRole.setSelected(
                        landmark.role() == LandmarkRole.FIT);
                landmarkCheckRole.setSelected(
                        landmark.role() == LandmarkRole.CHECK);
            } finally {
                updating = false;
            }
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Selected " + landmark.id() + ". "
                    + "Drag either generic landmark marker to adjust it, "
                    + "change FIT/CHECK role, or remove it."));
        }, () -> setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                "Selected landmark is no longer active on this plane.")));
    }

    private void setSelectedLandmarkRole(final LandmarkRole role) {
        final String identifier = landmarkId.getText().trim();
        if (identifier.isEmpty() || modelLandmark(identifier).isEmpty()) {
            return;
        }
        try {
            controller.setLandmarkRole(identifier, role);
            setWrappedLabelText(landmarkCaptureStatus, wrappedHtml(
                    "Set " + identifier + " to " + role + "."));
        } catch (final RuntimeException error) {
            showError("Landmark role not changed", messageOf(error));
        }
    }

    private static String localWarpStatusText(
            final ReviewViewModel model,
            final int fitPairs,
            final int checkPairs) {
        final var diagnostics = model.reviewState().content().localWarp()
                .orElseThrow().diagnostics();
        return String.format(Locale.ROOT,
                "<b>MANUAL_LOCAL_WARP active</b> — %d FIT, %d CHECK; "
                + "FIT RMS %.2f px; CHECK RMS %s; minimum Jacobian %.3f; "
                + "maximum anisotropy %.3f. Global transform handles are "
                + "disabled until this warp is cleared or undone.",
                fitPairs, checkPairs, diagnostics.fitRms(),
                diagnostics.checkRms().isPresent()
                        ? String.format(Locale.ROOT, "%.2f px",
                        diagnostics.checkRms().getAsDouble())
                        : "unavailable",
                diagnostics.minimumJacobianDeterminant(),
                diagnostics.maximumAnisotropy());
    }

    private static String hemisphereWarpStatusText(
            final ReviewViewModel model) {
        final var warp = model.reviewState().content().hemisphereWarp()
                .orElseThrow();
        final var diagnostics = warp.diagnostics();
        return String.format(Locale.ROOT,
                "<b>REVIEWER_CONTROLLED_MANUAL_WARP active</b> — atlas-left %d controls; "
                + "atlas-right %d controls. Influence is locally supported, "
                + "the seam and opposite side stay fixed, and the same tissue-space "
                + "field remains active when the plane sliders change. Controls "
                + "are reviewer geometry, not automatic evidence.",
                diagnostics.atlasLeftControlCount(),
                diagnostics.atlasRightControlCount());
    }

    private static String outlineWarpStatusText(
            final ReviewViewModel model) {
        return model.reviewState().content().outlineWarp().map(warp -> {
            if (warp instanceof org.atlasalign.application.manual
                    .BoundaryAuthoritativeTransform2D exact) {
                return String.format(Locale.ROOT,
                        "<b>REVIEWED_OUTLINE_MAP active</b> — the reviewed full-section boundary is exact by construction; all copied atlas ROIs use the same piecewise-affine map. Hash %s… Manual refinements below are applied afterward. This is reviewer-controlled geometry, not automatic confidence.",
                        exact.contentSha256().substring(0, 12));
            }
            if (warp instanceof org.atlasalign.application.manual.StackedPieceTransform2D) {
                return ReviewController.STACKED_BORDER_STATUS;
            }
            final var legacy = (org.atlasalign.application.manual
                    .ManualOutlineWarp2D) warp;
            final var diagnostics = legacy.diagnostics();
            return String.format(Locale.ROOT,
                    "<b>MANUAL_OUTLINE_WARP active</b> — four boundary anchors confirmed; "
                    + "all copied atlas ROIs use %s. Minimum Jacobian %.3f; "
                    + "maximum anisotropy %.3f; hash %s… Manual transforms below are applied after this warp.",
                    legacy.algorithmRevision(),
                    diagnostics.minimumJacobianDeterminant(),
                    diagnostics.maximumAnisotropy(),
                    diagnostics.contentSha256().substring(0, 12));
        }).orElse("Manual outline warp inactive.");
    }

    private java.util.Optional<LandmarkPair> modelLandmark(
            final String identifier) {
        return controller.state().content().activeLandmarks().stream()
                .filter(landmark -> landmark.anatomicalHandleMetadata()
                        .isEmpty())
                .filter(landmark -> landmark.id().equals(identifier))
                .findFirst();
    }

    private static double number(final JTextField field) {
        return Double.parseDouble(field.getText().trim());
    }

    private static String numberText(final double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String landmarkTableText(
            final ReviewViewModel model) {
        final var landmarks = model.reviewState().content()
                .activeLandmarks().stream()
                .filter(landmark -> landmark.anatomicalHandleMetadata()
                        .isEmpty())
                .toList();
        final var allLandmarks = model.reviewState().content().landmarks()
                .stream()
                .filter(landmark -> landmark.anatomicalHandleMetadata()
                        .isEmpty())
                .toList();
        if (landmarks.isEmpty() && allLandmarks.isEmpty()) {
            return "No active landmark pairs at this level.";
        }
        final var residuals = landmarks.stream()
                .map(landmark -> residualFor(model, landmark)).toList();
        final StringBuilder text = new StringBuilder();
        if (landmarks.isEmpty()) {
            text.append("No active pairs on this exact plane.\n");
        } else {
            text.append(
                "ID | Role | Atlas (x, y) | Tissue (x, y) | residual px\n");
        }
        for (int index = 0; index < landmarks.size(); index++) {
            final LandmarkPair landmark = landmarks.get(index);
            text.append(landmark.id())
                    .append(" | ")
                    .append(landmark.role())
                    .append(" | ")
                    .append(numberText(landmark.atlasPoint().x()))
                    .append(", ")
                    .append(numberText(landmark.atlasPoint().y()))
                    .append(" | ")
                    .append(numberText(landmark.previewPoint().x()))
                    .append(", ")
                    .append(numberText(landmark.previewPoint().y()))
                    .append(" | ")
                    .append(numberText(residuals.get(index)))
                    .append('\n');
        }
        final double fitRms = rms(landmarks.stream()
                .filter(landmark -> landmark.role() == LandmarkRole.FIT)
                .mapToDouble(landmark -> residualFor(model, landmark))
                .toArray());
        final double checkRms = rms(landmarks.stream()
                .filter(landmark -> landmark.role() == LandmarkRole.CHECK)
                .mapToDouble(landmark -> residualFor(model, landmark))
                .toArray());
        if (Double.isFinite(fitRms)) {
            text.append("FIT RMS: ").append(numberText(fitRms))
                    .append(" preview px");
        }
        if (Double.isFinite(checkRms)) {
            text.append("\nCHECK RMS: ").append(numberText(checkRms))
                    .append(" preview px (held out)");
        }
        final var inactive = allLandmarks.stream()
                .filter(pair -> !landmarks.contains(pair)).toList();
        if (!inactive.isEmpty()) {
            text.append("\n\nInactive pairs (different atlas plane):\n");
            for (final LandmarkPair pair : inactive) {
                text.append(pair.id()).append(" [").append(pair.role())
                        .append("] — level ")
                        .append(pair.coronalLevel()
                                .zeroBasedAnteriorPosteriorIndex())
                        .append(", sagittal ")
                        .append(numberText(pair.atlasPlaneTilt()
                                .sagittalDegrees()))
                        .append("°, horizontal ")
                        .append(numberText(pair.atlasPlaneTilt()
                                .horizontalDegrees())).append("°\n");
            }
        }
        return text.toString();
    }

    private static double residualFor(
            final ReviewViewModel model,
            final LandmarkPair landmark) {
        try {
            final Point2D mapped = model.reviewState().mapAtlasToPreview(
                    landmark.atlasPoint());
            return Math.hypot(mapped.x() - landmark.previewPoint().x(),
                    mapped.y() - landmark.previewPoint().y());
        } catch (final RuntimeException outsideReviewedDomain) {
            return Double.NaN;
        }
    }

    private static double rms(final double[] values) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double sum = 0;
        for (final double value : values) {
            sum += value * value;
        }
        return Math.sqrt(sum / values.length);
    }

    private static String confidenceText(
            final ReviewViewModel model) {
        final StringBuilder text = new StringBuilder()
                .append("Category: ")
                .append(model.confidence().category())
                .append('\n');
        for (final String reason : model.confidence().reasons()) {
            text.append("• ").append(reason).append('\n');
        }
        text.append('\n');
        for (final ConfidenceEvidence evidence
                : model.confidence().evidence()) {
            text.append(evidence.metric())
                    .append(": ")
                    .append(evidence.status());
            if (evidence.value().isPresent()) {
                text.append(" — ")
                        .append(String.format(
                                Locale.ROOT,
                                "%.4g",
                                evidence.value().getAsDouble()));
                if (!evidence.unit().isBlank()) {
                    text.append(' ').append(evidence.unit());
                }
            }
            text.append('\n')
                    .append("  ")
                    .append(evidence.explanation())
                    .append('\n');
        }
        final var genericLandmarks = model.reviewState().content()
                .activeLandmarks().stream()
                .filter(landmark -> landmark.anatomicalHandleMetadata()
                        .isEmpty())
                .toList();
        if (!genericLandmarks.isEmpty()) {
            text.append("\nActive landmark pairs:\n");
            for (final LandmarkPair landmark : genericLandmarks) {
                text.append("• ").append(landmark.id()).append('\n');
            }
        }
        return text.toString();
    }

    private static String automaticPlaneGuidance(
            final ReviewViewModel model) {
        final var basis = model.reviewState().basis();
        final var initialization = basis
                .automaticPlaneInitialization();
        if (initialization.predictionApplied()) {
            return wrappedHtml(
                    "The verified ensemble tilt was applied to the initial atlas reslice and baseline registration. Source pixels and the immutable DeepSlice prediction remain unchanged.");
        }
        if (basis.initialPlaneProposal()
                .flatMap(InitialPlaneProposal::prediction).isEmpty()) {
            return wrappedHtml(
                    "No verified automatic tilt prediction exists for this session. The atlas started from the explicit manual/fallback coronal plane. Reasons: "
                            + String.join(" ",
                            initialization.eligibility().reasons()));
        }
        return wrappedHtml(
                "The predicted tilt is review-only guidance for this case; the initial atlas plane remained coronal. Reasons: "
                        + String.join(" ",
                        initialization.eligibility().reasons()));
    }

    private static String automaticProvenanceText(
            final ReviewViewModel model) {
        final var basis = model.reviewState().basis();
        final var initialization = basis.automaticPlaneInitialization();
        final StringBuilder text = new StringBuilder()
                .append("Eligibility: ")
                .append(initialization.eligibility().status())
                .append('\n')
                .append("Predicted plane applied: ")
                .append(initialization.predictionApplied())
                .append('\n')
                .append("Initial atlas tilt: sagittal ")
                .append(numberText(initialization.appliedTilt()
                        .sagittalDegrees()))
                .append("°, horizontal ")
                .append(numberText(initialization.appliedTilt()
                        .horizontalDegrees()))
                .append("°\n");
        for (final String reason
                : initialization.eligibility().reasons()) {
            text.append("• ").append(reason).append('\n');
        }
        basis.deepSliceInputProvenance().ifPresentOrElse(input -> text
                .append("\nExact DeepSlice input\n")
                .append("Condition: ").append(input.condition())
                .append('\n')
                .append("Dimensions: ").append(input.width())
                .append('×').append(input.height()).append('\n')
                .append("Pixel SHA-256: ")
                .append(input.pixelsSha256()).append('\n')
                .append("Synthetic-mask SHA-256: ")
                .append(input.syntheticMaskSha256()).append('\n')
                .append("Synthetic fraction: ")
                .append(input.syntheticPixelFraction()).append('\n')
                .append("Observed-tissue fraction: ")
                .append(input.observedTissueFraction().isPresent()
                        ? input.observedTissueFraction().getAsDouble()
                        : "unavailable")
                .append('\n'), () -> text.append(
                "\nExact DeepSlice input identity unavailable or inference not attempted.\n"));
        basis.initialPlaneProposal()
                .flatMap(InitialPlaneProposal::prediction)
                .flatMap(org.atlasalign.application.DeepSlicePlanePrediction
                        ::verifiedRuntimeProvenance)
                .ifPresent(runtime -> text
                        .append("\nVerified runtime\n")
                        .append("Release: ")
                        .append(runtime.verifiedReleaseId()).append('\n')
                        .append("Protocol: ")
                        .append(runtime.protocolVersion()).append('\n')
                        .append("Manifest SHA-256: ")
                        .append(runtime.manifestSha256()).append('\n'));
        return text.toString();
    }

    private static String setupPlaneOriginText(final ReviewViewModel model) {
        final var basis = model.reviewState().basis();
        final var initialization = basis.automaticPlaneInitialization();
        if (basis.initialPlaneProposal().isEmpty()) {
            return "<b>Starting plane unavailable.</b> Check the level and tilt below.";
        }
        final InitialPlaneProposal proposal = basis.initialPlaneProposal().orElseThrow();
        final int level = proposal.coronalLevel().zeroBasedAnteriorPosteriorIndex();
        if (basis.proposal().objectiveMode() == org.atlasalign.application.RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE) {
            return "<b>The tissue outline suggests one image half.</b> The atlas opened at the supplied level "
                    + level + ". Check the level and placement.";
        }
        return switch (proposal.source()) {
            case LOCAL_DEEPSLICE -> initialization.predictionApplied()
                    ? String.format(Locale.ROOT,
                            "<b>DeepSlice starting estimate.</b> Level %d with %.1f° left–right and %.1f° top–bottom tilt.",
                            level, initialization.appliedTilt().sagittalDegrees(),
                            initialization.appliedTilt().horizontalDegrees())
                    : "<b>DeepSlice suggested level " + level
                            + ".</b> The atlas opened at that level with zero tilt. Check both angles against the tissue.";
            case HALF_SECTION_ATLAS_MATCH -> "<b>Half-section atlas match. Level " + level
                    + ".</b> Check the fit, level, and anatomical side.";
            case MANUAL_ONLY -> "<b>Supplied starting level " + level + ".</b> Automatic estimation was off.";
            case MANUAL_FALLBACK -> proposal.fallbackReason().orElseThrow()
                    == org.atlasalign.application.ManualFallbackReason.VIRTUAL_HALF_PREPARATION_MANUAL_REQUIRED
                    ? "<b>Check the level manually.</b> Tissue shape needs review. The atlas opened at the supplied level "
                            + level + "."
                    : "<b>Check the level manually.</b> DeepSlice did not return an estimate. The atlas opened at the supplied level "
                            + level + ".";
        };
    }

    static String initialProposalText(final AlignmentReviewBasis basis) {
        if (basis.initialPlaneProposal().isEmpty()) {
            return "Initial proposal provenance unavailable";
        }
        final InitialPlaneProposal proposal = basis.initialPlaneProposal().orElseThrow();
        final var initialization = basis.automaticPlaneInitialization();
        if (proposal.source() == InitialPlaneSource.HALF_SECTION_ATLAS_MATCH) {
            return "<html><table width='" + CONTROL_TEXT_WIDTH
                    + "'><tr><td><b>Half-section atlas match</b><br>The tissue outline and image features suggested level "
                    + proposal.coronalLevel().zeroBasedAnteriorPosteriorIndex()
                    + " and the starting placement. The cutting angles start at zero."
                    + "<br>Confirm the anatomical side during review.</td></tr></table></html>";
        }
        if (proposal.source() == InitialPlaneSource.MANUAL_ONLY) {
            return "<html><table width='" + CONTROL_TEXT_WIDTH
                    + "'><tr><td><b>Registration mode: Manual-only</b>"
                    + "<br>Automatic proposal: not run — disabled for this session."
                    + "<br>Starting atlas plane: manual default, level "
                    + proposal.coronalLevel().zeroBasedAnteriorPosteriorIndex()
                    + ".<br>Automatic results were not requested or claimed."
                    + "<br>Reflection and laterality require explicit review."
                    + "</td></tr></table></html>";
        }
        final StringBuilder text = new StringBuilder(
                "<html><table width='" + CONTROL_TEXT_WIDTH
                        + "'><tr><td>Initial proposal: ")
                .append(proposal.source())
                .append(", level ")
                .append(proposal.coronalLevel()
                        .zeroBasedAnteriorPosteriorIndex());
        text.append("<br>Eligibility: ")
                .append(initialization.eligibility().status());
        proposal.prediction().ifPresent(prediction -> {
            text.append(String.format(
                    Locale.ROOT,
                    ", ensemble sagittal %.2f°, horizontal %.2f°",
                    prediction.sagittalTiltDegrees(),
                    prediction.horizontalTiltDegrees()));
            prediction.diagnostics().ifPresent(diagnostics -> {
                if (prediction.hasPrimarySecondaryCaution()) {
                    final var primary = diagnostics.primary().geometry();
                    final var secondary = diagnostics.secondary().geometry();
                    text.append(String.format(
                            Locale.ROOT,
                            "<br><b>Diagnostic caution:</b> primary level "
                                    + "%d, sagittal %.2f°, horizontal %.2f°; "
                                    + "secondary level %d, sagittal %.2f°, "
                                    + "horizontal %.2f°. This disagreement "
                                    + "does not alter the transform or overlay.",
                            primary.zeroBasedAnteriorPosteriorIndex(),
                            primary.sagittalTiltDegrees(),
                            primary.horizontalTiltDegrees(),
                            secondary.zeroBasedAnteriorPosteriorIndex(),
                            secondary.sagittalTiltDegrees(),
                            secondary.horizontalTiltDegrees()));
                }
            });
        });
        proposal.fallbackReason().ifPresent(reason -> text
                .append("<br>Fallback: ")
                .append(reason)
                .append(" — ")
                .append(proposal.fallbackMessage().orElse("")));
        final boolean hasPrediction = proposal.prediction().isPresent();
        return text.append(
                initialization.predictionApplied()
                        ? "<br>The ensemble tilt initialized the verified 3D atlas reslice and baseline registration."
                        : hasPrediction
                        ? "<br>The ensemble tilt remains diagnostic; the initial atlas plane is coronal."
                        : "<br>No verified automatic tilt prediction exists; the initial atlas plane is the explicit manual/fallback coronal plane."
                ).append(
                        "<br>Cutting-plane controls resample only the verified 3D atlas."
                        + "<br>Reflection and laterality require explicit review."
                        + "</td></tr></table></html>")
                .toString();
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
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(title),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (final Component component : components) {
            component.setMaximumSize(new Dimension(
                    Integer.MAX_VALUE,
                    Math.max(24, component.getPreferredSize().height)));
            if (component instanceof JComponent swingComponent) {
                swingComponent.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
            panel.add(component);
        }
        return panel;
    }

    private static JPanel statusSection(final String message) {
        final JLabel status = wrappedLabel(message);
        status.setToolTipText(message);
        return section("Current step", status);
    }

    /** Action labels retain their measured font width; status text alone truncates. */
    private static JPanel actionGrid(final AbstractButton... buttons) {
        final JPanel panel = new JPanel(new GridLayout(0, 1, 3, 3));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (final AbstractButton button : buttons) {
            final Insets insets = button.getInsets();
            final int width = button.getFontMetrics(button.getFont())
                    .stringWidth(button.getText())
                    + insets.left + insets.right + 18;
            final int height = Math.max(28,
                    button.getPreferredSize().height);
            button.setPreferredSize(new Dimension(width, height));
            button.setMinimumSize(new Dimension(width, height));
            panel.add(button);
        }
        return panel;
    }

    private static JPanel verticalPanel() {
        final JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    private static JPanel scrollableVerticalPanel() {
        final JPanel panel = new ViewportWidthPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    /** A vertical inspector must always shrink to the viewport width. */
    private static final class ViewportWidthPanel extends JPanel
            implements Scrollable {

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(
                final Rectangle visibleRect,
                final int orientation,
                final int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(
                final Rectangle visibleRect,
                final int orientation,
                final int direction) {
            return Math.max(16, visibleRect.height - 16);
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

    private static JLabel wrappedLabel(final String text) {
        return new JLabel(wrappedHtml(text));
    }

    private static JLabel wrappedLabel(final String text, final int textWidth) {
        return new JLabel(wrappedHtml(text, textWidth));
    }

    /** Re-measures a dynamic HTML label after its text begins to wrap. */
    private static void setWrappedLabelText(
            final JLabel label,
            final String text) {
        label.setText(text);
        label.setPreferredSize(null);
        final Dimension preferred = label.getPreferredSize();
        label.setPreferredSize(preferred);
        label.setMaximumSize(new Dimension(
                Integer.MAX_VALUE, Math.max(24, preferred.height)));
    }

    private static String wrappedHtml(final String text) {
        return wrappedHtml(text, CONTROL_TEXT_WIDTH);
    }

    private static String wrappedHtml(final String text, final int textWidth) {
        return "<html><table width='" + textWidth
                + "'><tr><td>" + text + "</td></tr></table></html>";
    }

    private static JScrollPane verticalScroll(final JPanel panel) {
        final JScrollPane scroll = new JScrollPane(panel);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private static JScrollPane namedVerticalScroll(
            final JPanel panel,
            final String name) {
        final JScrollPane scroll = verticalScroll(panel);
        scroll.setName(name);
        return scroll;
    }

    private static JScrollPane textScroll(final JTextArea text) {
        // JTextArea's column-based default preferred width can otherwise make
        // a tab demand more space than the narrow control viewport even when
        // line wrapping is enabled.
        final Dimension natural = text.getPreferredSize();
        text.setColumns(22);
        text.setPreferredSize(new Dimension(
                CONTROL_TEXT_WIDTH, natural.height));
        text.setMinimumSize(new Dimension(0, natural.height));
        final JScrollPane scroll = new JScrollPane(text);
        scroll.setHorizontalScrollBarPolicy(
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setPreferredSize(new Dimension(
                CONTROL_TEXT_WIDTH + 18, natural.height + 4));
        return scroll;
    }

    private static JPanel buttonRow(
            final Component... buttons) {
        // The minimum control pane is deliberately narrow (300 px). A
        // single vertical column keeps every button reachable at that width;
        // vertical scrolling is preferable to a clipped second column.
        final JPanel row = new JPanel(new GridLayout(0, 1, 4, 4));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (final Component button : buttons) {
            row.add(button);
        }
        return row;
    }

    private static String colorHex(final Color color) { return String.format(java.util.Locale.ROOT, "#%06x", color.getRGB() & 0xffffff); }
    private static <T extends JComponent> T displayOnly(final T control, final String name) {
        control.setName(name); control.putClientProperty("displayOnlyControl", true); return control;
    }

    private static JPanel compactToolbarRow() {
        // FlowLayout wraps controls, so its host must reserve every wrapped row.
        // A fixed 34-pixel height clipped the second row on supported small windows.
        final JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 1)) {
            @Override
            public Dimension getPreferredSize() {
                final java.awt.Container host = getParent() == null ? null
                        : getParent().getParent();
                final int available = host != null && host.getWidth() > 0
                        ? host.getWidth() : 800;
                final Insets insets = getInsets();
                final int rowWidth = Math.max(1, available - insets.left - insets.right - 12);
                int used = 0;
                int rowHeight = 0;
                int height = insets.top + insets.bottom + 2;
                for (final Component child : getComponents()) {
                    if (!child.isVisible()) { continue; }
                    final Dimension size = child.getPreferredSize();
                    final int gap = used == 0 ? 0 : 6;
                    if (used > 0 && used + gap + size.width > rowWidth) {
                        height += rowHeight + 1;
                        used = 0;
                        rowHeight = 0;
                    }
                    used += (used == 0 ? 0 : 6) + size.width;
                    rowHeight = Math.max(rowHeight, size.height);
                }
                return new Dimension(available, Math.max(34, height + rowHeight));
            }

            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }

            @Override
            public Dimension getMinimumSize() {
                return new Dimension(0, getPreferredSize().height);
            }
        };
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private static JPanel compactRow(final Component... controls) {
        final JPanel row = new JPanel(new FlowLayout(
                FlowLayout.LEFT, 5, 0));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        for (final Component control : controls) {
            if (control instanceof JComponent component) {
                final Dimension preferred = component.getPreferredSize();
                component.setPreferredSize(new Dimension(
                        preferred.width, Math.min(30,
                        Math.max(26, preferred.height))));
            }
            row.add(control);
        }
        return row;
    }

    private static <T extends JComponent> T compactWidth(
            final T component,
            final int width) {
        final Dimension preferred = component.getPreferredSize();
        component.setPreferredSize(new Dimension(
                width, Math.min(30, Math.max(26, preferred.height))));
        return component;
    }

    private static <T extends AbstractButton> T compactMeasured(
            final T button) {
        final Insets insets = button.getInsets();
        final int width = button.getFontMetrics(button.getFont())
                .stringWidth(button.getText())
                + insets.left + insets.right + 12;
        final int height = Math.min(30,
                Math.max(28, button.getPreferredSize().height));
        button.setPreferredSize(new Dimension(width, height));
        button.setMinimumSize(new Dimension(width, height));
        return button;
    }

    private static String ellipsize(
            final String text,
            final int maximumCharacters) {
        final String value = Objects.requireNonNull(text, "text").trim();
        if (value.length() <= maximumCharacters) {
            return value;
        }
        return value.substring(0, maximumCharacters - 1).stripTrailing()
                + "…";
    }

    private static JButton button(
            final String label,
            final Runnable action) {
        final JButton button = new JButton(label);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static void addField(
            final JPanel panel,
            final GridBagConstraints constraints,
            final int row,
            final String label,
            final JTextField field) {
        constraints.gridy = row;
        constraints.gridx = 0;
        constraints.gridwidth = 1;
        constraints.weightx = 0;
        panel.add(new JLabel(label), constraints);
        constraints.gridx = 1;
        constraints.gridwidth = 3;
        constraints.weightx = 1;
        panel.add(field, constraints);
    }

    private static String messageOf(final Throwable error) {
        return error.getMessage() == null
                || error.getMessage().isBlank()
                ? error.getClass().getSimpleName()
                : error.getMessage();
    }

    private void setOrientation(
            final AtlasOrientation value) {
        if (!updating) {
            controller.setOrientation(value);
        }
    }

    private void setHemisphere(
            final ObservedAnatomicalHemisphere value) {
        final boolean enabled = switch (value) {
            case LEFT -> hemisphereLeft.isEnabled();
            case RIGHT -> hemisphereRight.isEnabled();
            case UNSURE -> hemisphereUnsure.isEnabled();
            case BOTH -> false;
        };
        if (!updating && enabled) {
            cancelBoundaryFitIfActive();
            controller.setObservedHemisphere(value);
            if (latestModel != null
                    && latestModel.reviewState().content()
                    .reviewSectionMode() == ReviewSectionMode.HALF
                    && (value == ObservedAnatomicalHemisphere.LEFT
                    || value == ObservedAnatomicalHemisphere.RIGHT)) {
                final boolean left = value
                        == ObservedAnatomicalHemisphere.LEFT;
                setActiveAtlasSideSelection(left
                        ? ManualHemisphereWarp2D.AtlasSide.LEFT
                        : ManualHemisphereWarp2D.AtlasSide.RIGHT);
                canvas.setActiveHemisphereSide(left
                        ? ManualHemisphereWarp2D.AtlasSide.LEFT
                        : ManualHemisphereWarp2D.AtlasSide.RIGHT);
            }
        }
    }

    private void selectOrientation(
            final AtlasOrientation value) {
        orientationUnconfirmed.setSelected(
                value == AtlasOrientation
                        .UNCONFIRMED_PROVISIONAL_DIRECT);
        orientationDirect.setSelected(
                value == AtlasOrientation
                        .CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT);
        orientationReflected.setSelected(
                value == AtlasOrientation
                        .CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT);
    }

    private void selectHemisphere(
            final ObservedAnatomicalHemisphere value) {
        hemisphereLeft.setSelected(
                value == ObservedAnatomicalHemisphere.LEFT);
        hemisphereRight.setSelected(
                value == ObservedAnatomicalHemisphere.RIGHT);
        hemisphereUnsure.setSelected(
                value == ObservedAnatomicalHemisphere.UNSURE);
    }

    private void setHemisphereEnabled(final ReviewViewModel model) {
        if (model.reviewState().content().hasStackedPieceFit()) {
            hemisphereLeft.setEnabled(false);
            hemisphereRight.setEnabled(false);
            hemisphereUnsure.setEnabled(false);
            return;
        }
        final SectionGeometry geometry = model.geometry();
        if (geometry == SectionGeometry.PARTIAL_OR_DAMAGED) {
            hemisphereLeft.setEnabled(true);
            hemisphereRight.setEnabled(true);
            hemisphereUnsure.setEnabled(true);
            return;
        }
        final boolean confirmed = model.orientation().confirmed();
        final boolean imageLeftIsAtlasLeft =
                !model.orientation().reflected();
        final boolean expectedLeft =
                (geometry == SectionGeometry.IMAGE_LEFT_HALF
                        && imageLeftIsAtlasLeft)
                || (geometry == SectionGeometry.IMAGE_RIGHT_HALF
                        && !imageLeftIsAtlasLeft);
        final boolean expectedRight =
                (geometry == SectionGeometry.IMAGE_RIGHT_HALF
                        && imageLeftIsAtlasLeft)
                || (geometry == SectionGeometry.IMAGE_LEFT_HALF
                        && !imageLeftIsAtlasLeft);
        hemisphereLeft.setEnabled(confirmed && expectedLeft);
        hemisphereRight.setEnabled(confirmed && expectedRight);
        hemisphereUnsure.setEnabled(confirmed
                && (expectedLeft || expectedRight));
    }

    private Optional<ManualHemisphereWarp2D.AtlasSide> suggestedHalfFitSide(
            final ReviewViewModel model) {
        return HalfFitSideSuggestion.atlasSideFor(
                model.geometry(), model.orientation(),
                model.observedHemisphere());
    }

    private void updateHalfFitSideSuggestion(
            final ReviewViewModel model,
            final ReviewSectionMode renderedMode) {
        final boolean half = renderedMode == ReviewSectionMode.HALF;
        halfFitSideSuggestion.setVisible(half);
        if (!half) {
            return;
        }
        final Optional<ManualHemisphereWarp2D.AtlasSide> fitSide =
                suggestedHalfFitSide(model);
        final String text;
        if (fitSide.isEmpty()) {
            text = "Choose Direct or Reflected, then use the detected image half for fitting; select L or R only when you know the anatomy.";
        } else if (model.observedHemisphere()
                == ObservedAnatomicalHemisphere.UNSURE) {
            final String imageSide = model.geometry()
                    == SectionGeometry.IMAGE_LEFT_HALF
                    ? "image-left" : "image-right";
            final String orientation = model.orientation().reflected()
                    ? "Reflected" : "Direct";
            text = "Suggested fit side: Atlas "
                    + fitSide.orElseThrow().name().toLowerCase(Locale.ROOT)
                    + " from the " + imageSide + " half under "
                    + orientation + ". This is a fit suggestion; anatomical laterality remains unsure.";
        } else {
            text = "Selected visible anatomical side: "
                    + model.observedHemisphere().name().toLowerCase(
                            Locale.ROOT)
                    + "; Border uses Atlas "
                    + fitSide.orElseThrow().name().toLowerCase(Locale.ROOT)
                    + ".";
        }
        setWrappedLabelText(halfFitSideSuggestion,
                wrappedHtml(text, 260));
    }

    private static void group(
            final AbstractButton... buttons) {
        final ButtonGroup group = new ButtonGroup();
        for (final AbstractButton button : buttons) {
            group.add(button);
        }
    }

    private static void setEnabledRecursively(
            final Component component, final boolean enabled) {
        if (component == null) {
            return;
        }
        component.setEnabled(enabled);
        if (component instanceof java.awt.Container container) {
            for (final Component child : container.getComponents()) {
                setEnabledRecursively(child, enabled);
            }
        }
    }
}
