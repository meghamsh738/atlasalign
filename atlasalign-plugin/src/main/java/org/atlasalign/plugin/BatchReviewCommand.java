package org.atlasalign.plugin;

import org.atlasalign.plugin.ui.PluginBranding;
import org.atlasalign.plugin.setup.RuntimeSettings;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import org.atlasalign.plugin.batch.BatchInputFactory;
import org.atlasalign.plugin.batch.BatchLaunchSettings;
import org.atlasalign.plugin.batch.BatchProjectSession;
import org.atlasalign.plugin.batch.BatchReviewItem;
import org.atlasalign.plugin.batch.BatchSourceContext;
import org.atlasalign.plugin.batch.SlideSuggestionRules;
import org.atlasalign.plugin.batch.WholeSlideBatchWindow;
import org.scijava.command.Command;
import org.scijava.command.CommandService;
import org.scijava.log.LogService;
import org.scijava.plugin.Parameter;
import org.scijava.plugin.Plugin;

/** Creates a persistent queue from marked whole-slide sections or open images. */
@Plugin(
        type = Command.class,
        menuPath = "Plugins>AtlasAlign Lite>Batch / Whole-Slide Review",
        description = "Review marked tissue sections or open images as an autosaved AtlasAlign queue")
public final class BatchReviewCommand implements Command {

    @Parameter(visibility = org.scijava.ItemVisibility.MESSAGE, persist = false)
    private String authorCredit = PluginBranding.CREDIT;

    static final String DETECT_SECTIONS = "Find sections in current whole slide";
    static final String MARKED_SECTIONS =
            "ROI Manager markers in current whole slide";
    static final String OPEN_IMAGES = "Each open Fiji image";

    @Parameter(label = "Current whole-slide image", required = false)
    private ImagePlus sourceImage;

    @Parameter(label = "Batch source", choices = {
        DETECT_SECTIONS, MARKED_SECTIONS, OPEN_IMAGES
    })
    private String sourceMode = DETECT_SECTIONS;

    @Parameter(label = "Import selected ROI Manager markers only",
            description = "Off: import every marker, even if one is highlighted. "
                    + "On: import only explicitly selected markers.", persist = false)
    private boolean selectedMarkersOnly;

    @Parameter(label = "Project folder", style = "directory")
    private File projectFolder;

    @Parameter(label = "Channel for alignment (1 = first channel)", min = "1",
            description = "Use the stain with clear tissue anatomy. Export channels are chosen separately.")
    private int registrationChannel = 1;

    @Parameter(label = "Preview longest edge (pixels)", min = "64",
            description = "Smaller previews prepare faster. Original image pixels stay unchanged.")
    private int maximumPreviewDimension = 2_048;

    @Parameter(label = "Starting atlas slice for the first section (0–527)",
            min = "0", max = "527")
    private int firstCoronalLevel = 264;

    @Parameter(label = "Atlas-slice step between sections (0 = same start)",
            min = "-527", max = "527")
    private int coronalLevelStep;

    @Parameter(label = "Run DeepSlice separately for every section", persist = false)
    private boolean useLocalDeepSlice = new RuntimeSettings().suggestInitialLevelByDefault();

    @Parameter(label = "Verified local DeepSlice runtime",
            style = "directory", persist = false)
    private File deepSliceRuntimeDirectory =
            new RuntimeSettings().paths().deepSliceRuntime().toFile();

    @Parameter(label = "DeepSlice model and work folder",
            style = "directory", persist = false)
    private File deepSliceWorkDirectory =
            new RuntimeSettings().paths().deepSliceWork().toFile();

    @Parameter(label = "Verified Allen atlas cache",
            style = "directory", persist = false)
    private File atlasCacheDirectory =
            new RuntimeSettings().paths().atlasCache().toFile();

    @Parameter
    private CommandService commandService;

    @Parameter
    private LogService log;

    @Override
    public void run() {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException(
                    "The batch review queue requires a graphical Fiji session");
        }
        ReviewAlignmentCommand.runAwayFromSwingEventThread(this::prepareBatch,
                error -> { throw error; });
    }

    private void prepareBatch() {
        try {
            new RuntimeSettings().saveDeepSlice(
                    deepSliceRuntimeDirectory.toPath(), deepSliceWorkDirectory.toPath());
            final BatchInputFactory factory = new BatchInputFactory();
            if (!OPEN_IMAGES.equals(sourceMode) && sourceImage == null) {
                throw new IllegalArgumentException(
                        "Choose the open whole-slide image containing the section markers");
            }
            final BatchSourceContext wholeSlide = OPEN_IMAGES.equals(sourceMode)
                    ? null : factory.wholeSlideSource(sourceImage);
            final List<BatchReviewItem> items = createItems(factory);
            final Path directory = projectDirectory(items, wholeSlide);
            final BatchProjectSession project = wholeSlide == null
                    ? new BatchProjectSession(directory.getFileName().toString(),
                            directory, items)
                    : new BatchProjectSession(directory.getFileName().toString(),
                            directory, items, List.of(wholeSlide));
            if (wholeSlide != null) {
                project.setSuggestionRules(wholeSlide.id(),
                        SlideSuggestionRules.defaults(Math.min(registrationChannel,
                                wholeSlide.source().getNChannels())));
            }
            final BatchLaunchSettings settings = new BatchLaunchSettings(
                    registrationChannel, maximumPreviewDimension,
                    useLocalDeepSlice, deepSliceRuntimeDirectory,
                    deepSliceWorkDirectory, atlasCacheDirectory);
            log.info("AtlasAlign batch project: " + project.projectFile()
                    + "; queued items=" + items.size()
                    + "; source mode=" + sourceMode);
            SwingUtilities.invokeLater(() -> WholeSlideBatchWindow.open(
                    project, settings, commandService, DETECT_SECTIONS.equals(sourceMode)));
        } catch (final RuntimeException error) {
            final String message = rootMessage(error);
            log.error("AtlasAlign batch queue was not created: " + message,
                    error);
            JOptionPane.showMessageDialog(null, message,
                    "AtlasAlign batch review",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private List<BatchReviewItem> createItems(
            final BatchInputFactory factory) {
        if (OPEN_IMAGES.equals(sourceMode)) {
            final int[] imageIds = WindowManager.getIDList();
            final List<ImagePlus> open = imageIds == null ? List.of()
                    : Arrays.stream(imageIds).mapToObj(
                            WindowManager::getImage).toList();
            return factory.openImages(open, firstCoronalLevel,
                    coronalLevelStep);
        }
        if (sourceImage == null) {
            throw new IllegalArgumentException(
                    "Choose the open whole-slide image containing the section markers");
        }
        if (DETECT_SECTIONS.equals(sourceMode)) return List.of();
        final RoiManager manager = RoiManager.getInstance2();
        if (manager == null) {
            return markedItems(factory, sourceImage, new Roi[0], new int[0],
                    selectedMarkersOnly, firstCoronalLevel, coronalLevelStep);
        }
        return markedItems(factory, sourceImage, manager.getRoisAsArray(),
                manager.getSelectedIndexes(), selectedMarkersOnly,
                firstCoronalLevel, coronalLevelStep);
    }

    static List<BatchReviewItem> markedItems(
            final BatchInputFactory factory,
            final ImagePlus source,
            final Roi[] availableMarkers,
            final int[] selectedIndexes,
            final boolean selectedOnly,
            final int firstLevel,
            final int levelStep) {
        final Roi[] markersArray = availableMarkers == null
                ? new Roi[0] : availableMarkers;
        if (markersArray.length == 0 && selectedOnly) {
            throw new IllegalArgumentException(
                    "Open ROI Manager and select the markers to import, or turn off the selected-markers-only option to start with an empty slide project.");
        }
        final List<Roi> markers = selectMarkers(markersArray,
                selectedIndexes == null ? new int[0] : selectedIndexes,
                selectedOnly);
        if (markers.isEmpty()) return List.of();
        try {
            return factory.markedSections(source, markers,
                    firstLevel, levelStep);
        } catch (final IllegalArgumentException invalid) {
            if ("ROI Manager contains no usable area markers".equals(
                    invalid.getMessage())) return List.of();
            throw invalid;
        }
    }

    static List<Roi> selectMarkers(
            final Roi[] allMarkers,
            final int[] selectedIndexes,
            final boolean selectedOnly) {
        if (!selectedOnly) {
            return List.copyOf(Arrays.asList(allMarkers));
        }
        if (selectedIndexes.length == 0) {
            throw new IllegalArgumentException(
                    "No ROI Manager markers are selected. Select the markers to import, "
                            + "or turn off 'Import selected ROI Manager markers only' to import all markers.");
        }
        return Arrays.stream(selectedIndexes).mapToObj(index -> {
            if (index < 0 || index >= allMarkers.length) {
                throw new IllegalArgumentException(
                        "The ROI Manager selection changed. Please select the markers again.");
            }
            return allMarkers[index];
        }).toList();
    }

    private Path projectDirectory(
            final List<BatchReviewItem> items,
            final BatchSourceContext wholeSlide) {
        if (projectFolder == null) {
            throw new IllegalArgumentException(
                    "Choose a folder for the autosaved batch project");
        }
        final Path parent = projectFolder.toPath()
                .toAbsolutePath().normalize();
        if (!Files.isDirectory(parent) || !Files.isWritable(parent)) {
            throw new IllegalArgumentException(
                    "The batch project folder must exist and be writable");
        }
        final String sourceName = wholeSlide == null
                ? items.get(0).section().sourceName() : wholeSlide.sourceName();
        final String base = safeToken(sourceName)
                + "__atlasalign_batch";
        Path candidate = parent.resolve(base);
        for (int suffix = 2; Files.exists(candidate); suffix++) {
            candidate = parent.resolve(String.format(Locale.ROOT,
                    "%s_%03d", base, suffix));
        }
        return candidate;
    }

    private static String safeToken(final String value) {
        final String token = value.trim()
                .replaceAll("[^A-Za-z0-9._+-]+", "_")
                .replaceAll("^_+|_+$", "");
        return token.isEmpty() ? "images" : token;
    }

    private static String rootMessage(final Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() == null
                ? root.getClass().getSimpleName() : root.getMessage();
    }
}
