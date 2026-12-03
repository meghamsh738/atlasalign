package org.atlasalign.plugin;

import ij.ImagePlus;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import loci.formats.ImageReader;
import loci.plugins.BF;
import loci.plugins.in.ImporterOptions;
import org.atlasalign.application.AllenCoronalLevel;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.manual.BoundaryWarpCandidate;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.plugin.review.BoundaryWarpSideState;
import org.atlasalign.plugin.review.BoundaryWarpViewState;
import org.atlasalign.plugin.review.ReviewCanvas;
import org.atlasalign.plugin.review.ReviewController;
import org.atlasalign.plugin.review.ReviewPreview;
import org.atlasalign.plugin.review.ReviewView;
import org.atlasalign.plugin.review.ReviewViewModel;
import org.atlasalign.plugin.review.SwingReviewPanel;

/**
 * Offscreen, unapplied Border preview for a single source TIFF.
 *
 * <p>Arguments: TIFF_PATH ATLAS_MANIFEST_OR_CACHE OUTPUT_DIR CHANNEL Z T
 * [INITIAL_LEVEL]. INITIAL_LEVEL is the zero-based Allen AP axis-0 index;
 * the ordinary plugin fallback, 264, is used when it is omitted.</p>
 */
public final class AssistantBorderPreview {
    private static final int DEFAULT_INITIAL_LEVEL = 264;
    private static final int MAXIMUM_PREVIEW_DIMENSION = 2_048;
    private static final int BORDER_DENSITY = 24;
    private static final int CANVAS_WIDTH = 1_906;
    private static final int CANVAS_HEIGHT = 1_200;
    private static final long PLANE_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(3);
    private static final long FIT_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(20);
    private static final long BORDER_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(20);
    private static final long RENDER_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(3);
    private static final long TOTAL_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(8);

    private AssistantBorderPreview() { }

    public static void main(final String[] args) {
        if (args.length != 6 && args.length != 7) {
            System.err.println("Usage: AssistantBorderPreview <TIFF_PATH> <ATLAS_MANIFEST_OR_CACHE> <OUTPUT_DIR> <CHANNEL> <Z> <T> [INITIAL_LEVEL]");
            System.exit(2);
        }
        // This bridge uses Swing components as an offscreen production renderer.
        System.setProperty("java.awt.headless", "true");
        try {
            final Path privateHome = Path.of(System.getProperty("java.io.tmpdir"),
                    "atlasalign-assistant-border-preview-" + ProcessHandle.current().pid());
            Files.createDirectories(privateHome);
            System.setProperty("user.home", privateHome.toString());
        } catch (final IOException error) {
            System.err.println("Could not prepare isolated preview preferences: " + describe(error));
            System.exit(1);
        }
        final int exitCode = run(args);
        // The offscreen Swing event thread and ImageJ timers can outlive the
        // result file. This is a standalone CLI process, so always terminate
        // after cleanup and publication have completed.
        System.exit(exitCode);
    }

    private static int run(final String[] args) {
        final Map<String, Object> result = new LinkedHashMap<>();
        final List<String> warnings = new ArrayList<>();
        result.put("schema_version", "atlasalign.assistant-border-preview.v1");
        result.put("status", "failed");
        result.put("border_status", "failed");
        result.put("draft", true);
        result.put("apply_called", false);
        result.put("source_saved", false);
        result.put("anatomical_validation", "not_assessed");
        result.put("preview_scope", "outer atlas boundary geometry; interior anatomy and biological laterality are not validated");
        result.put("total_time_limit_seconds", TimeUnit.NANOSECONDS.toSeconds(TOTAL_TIMEOUT_NANOS));
        result.put("warnings", warnings);
        final Path output;
        try {
            output = Path.of(args[2]).toAbsolutePath().normalize();
            Files.createDirectories(output);
            result.put("output_dir", output.toString());
        } catch (final Exception error) {
            System.err.println("Could not prepare output directory: " + describe(error));
            return 1;
        }
        final long overallDeadline = System.nanoTime() + TOTAL_TIMEOUT_NANOS;

        ImagePlus source = null;
        ReviewController controller = null;
        SwingReviewPanel panel = null;
        String phase = "argument_validation";
        try {
            final Path tiff = Path.of(args[0]).toAbsolutePath().normalize();
            final Path atlasCache = atlasCacheRoot(Path.of(args[1]));
            final int channel = positiveInt(args[3], "CHANNEL");
            final int z = positiveInt(args[4], "Z");
            final int t = positiveInt(args[5], "T");
            final boolean initialLevelSupplied = args.length == 7;
            final int initialLevel = initialLevelSupplied
                    ? Integer.parseInt(args[6]) : DEFAULT_INITIAL_LEVEL;
            final AllenCoronalLevel requestedLevel = new AllenCoronalLevel(initialLevel);
            result.put("initial_level_supplied", initialLevelSupplied);
            result.put("input", mapOf(
                    "tiff", tiff.toString(),
                    "atlas_cache", atlasCache.toString(),
                    "channel", channel, "z", z, "t", t,
                    "initial_level", initialLevel,
                    "initial_level_supplied", initialLevelSupplied,
                    "initial_level_axis", "zero-based Allen anterior-posterior axis-0 index"));

            phase = "open_source_tiff";
            final SourceOpen opened = openSource(tiff);
            source = opened.image();
            result.put("source", mapOf(
                    "series_index", opened.seriesIndex(),
                    "series_count", opened.seriesCount(),
                    "resolution_count", opened.resolutionCount(),
                    "series_width", source.getWidth(),
                    "series_height", source.getHeight(),
                    "width", source.getWidth(),
                    "height", source.getHeight(),
                    "channels", source.getNChannels(),
                    "slices", source.getNSlices(),
                    "frames", source.getNFrames(),
                    "bit_depth", source.getBitDepth(),
                    "registration", mapOf("channel", channel, "z", z, "t", t)));
            final RegistrationInput registrationInput = new RegistrationInput(channel, z, t);

            phase = "prepare_production_review";
            final ReviewAlignmentCommand.ReviewLaunch launch =
                    ReviewAlignmentCommand.prepareReview(
                            source, registrationInput, MAXIMUM_PREVIEW_DIMENSION,
                            requestedLevel.zeroBasedAnteriorPosteriorIndex(),
                            atlasCache, Optional.empty(), false);
            final int selectedLevel = launch.session().state().content()
                    .coronalLevel().zeroBasedAnteriorPosteriorIndex();
            final var geometry = launch.session().state().basis().proposal().geometry();
            final SectionGeometry inferredShape = geometry.geometry();
            final ReviewSectionMode initialMode = launch.session().state().content()
                    .reviewSectionMode();
            final var tilt = launch.session().state().content().atlasPlaneTilt();
            result.put("selected_level", selectedLevel);
            result.put("selected_plane", mapOf(
                    "ap0", selectedLevel,
                    "sagittal_tilt_deg", tilt.sagittalDegrees(),
                    "horizontal_tilt_deg", tilt.horizontalDegrees(),
                    "source", initialLevelSupplied
                            ? "supplied_initial_level"
                            : "plugin_fallback_default"));
            result.put("inferred_shape", inferredShape.toString());
            result.put("review_section_mode", initialMode.toString());
            result.put("half_atlas_coverage", launch.session().state().content()
                    .halfAtlasCoverage().toString());
            result.put("orientation", launch.session().state().content()
                    .orientation().toString());
            result.put("anatomical_laterality", launch.session().state()
                    .observedAnatomicalHemisphere().toString());
            result.put("automatic_plane_inference_requested", false);
            result.put("source_pixel_sha256", launch.safePreview()
                    .verifiedSource().pixelSha256());
            result.put("preview_dimensions", mapOf(
                    "width", launch.safePreview().preview().mapping().previewWidth(),
                    "height", launch.safePreview().preview().mapping().previewHeight()));

            if (inferredShape == SectionGeometry.IMAGE_LEFT_HALF
                    || inferredShape == SectionGeometry.IMAGE_RIGHT_HALF) {
                final var suggestedSide = HalfFitSideSuggestion.atlasSideFor(
                        inferredShape, launch.session().state().content().orientation(),
                        launch.session().state().observedAnatomicalHemisphere());
                result.put("suggested_atlas_side", suggestedSide
                        .map(Enum::name).orElse(null));
                if (launch.session().state().observedAnatomicalHemisphere()
                        == ObservedAnatomicalHemisphere.UNSURE) {
                    warnings.add("Image-side geometry suggests Atlas "
                            + suggestedSide.map(Enum::name).orElse("side unclear")
                            + " under the current orientation; anatomical laterality remains unsure and needs confirmation.");
                }
            }
            if (inferredShape == SectionGeometry.PARTIAL_OR_DAMAGED) {
                warnings.add("Shape screening flagged possible missing tissue. Check the midline and any cut edge.");
            } else if (inferredShape == SectionGeometry.BILATERAL_REVIEW_REQUIRED) {
                warnings.add("The bilateral shape needs an explicit shape and side choice before a Border fit can be interpreted.");
            }
            if (initialMode == ReviewSectionMode.HALF) {
                warnings.add("Half-section placement uses the selected visible atlas side. Check the cut edge, midline, and any remaining opposite-side tissue before judging placement.");
            }

            phase = "create_headless_review_renderer";
            final ReviewAcceptanceVerification identities =
                    new ReviewAcceptanceVerification(
                            launch.safePreview().verifiedSource(),
                            ReviewAlignmentCommand.provenance(launch.verifiedAtlas()));
            final ReviewController createdController = ReviewController.forSwing(
                    launch.session(),
                    ReviewPreview.copyOf(launch.safePreview().preview()),
                    launch.atlasPlaneSource(), () -> identities);
            controller = createdController;
            createdController.initializeImageScope(registrationInput);
            final AtomicReference<ReviewViewModel> latestModel = new AtomicReference<>();
            final AtomicReference<String> viewError = new AtomicReference<>();
            final AtomicReference<SwingReviewPanel> panelReference = new AtomicReference<>();
            final SwingReviewPanel createdPanel = onEdt(
                    () -> new SwingReviewPanel(createdController));
            panel = createdPanel;
            panelReference.set(createdPanel);
            final ReviewView view = new ReviewView() {
                @Override public void render(final ReviewViewModel model) {
                    latestModel.set(model);
                    final SwingReviewPanel currentPanel = panelReference.get();
                    if (currentPanel != null) currentPanel.render(model);
                }

                @Override public void showError(final String title, final String message) {
                    viewError.set(title + ": " + message);
                }

                @Override public void reviewClosed() { }
            };
            onEdt(() -> { createdController.attach(view); return null; });
            awaitAtlasPlane(latestModel,
                    phaseTimeout(overallDeadline, PLANE_TIMEOUT_NANOS));
            if (viewError.get() != null) {
                warnings.add("Review renderer reported: " + viewError.get());
            }

            phase = "automatic_setup_placement";
            boolean shapeNeedsChoice = latestModel.get().needsSectionShapeChoice();
            result.put("shape_needs_reviewer_choice", shapeNeedsChoice);
            if (!shapeNeedsChoice && !controller.state().content().hasStackedPieceFit()) {
                if (controller.state().content().workflowMode()
                        == org.atlasalign.application.ReviewWorkflowMode.AUTOMATIC_REVIEW) {
                    controller.enterManualRefinement();
                }
                if (controller.setupFitRunning()) {
                    awaitSetupFit(controller,
                            phaseTimeout(overallDeadline, FIT_TIMEOUT_NANOS));
                } else if (controller.canAutoFitToSection()) {
                    controller.autoFitToSection();
                    awaitSetupFit(controller,
                            phaseTimeout(overallDeadline, FIT_TIMEOUT_NANOS));
                }
            }
            final String setupStatus = controller.setupFitStatus();
            final boolean hasStackedPieceFit = controller.state().content()
                    .hasStackedPieceFit();
            result.put("setup_fit", mapOf(
                    "status", setupStatus,
                    "outline_warp_present", controller.state().content()
                            .outlineWarp().isPresent(),
                    "stacked_piece_fit_present", hasStackedPieceFit,
                    "running", controller.setupFitRunning()));
            if (!setupStatus.startsWith("Auto-fit complete") && !hasStackedPieceFit) {
                warnings.add("Setup did not report a completed single-outline fit: "
                        + setupStatus);
            }

            phase = "await_production_atlas_overlay";
            prepareCanvas(panel);
            final BoundaryWarpViewState setupBorderState = controller.boundaryWarpState();
            final ReviewViewModel setupModel = awaitCurrentModel(latestModel,
                    controller.state().contentRevision(), setupBorderState,
                    phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
            final CanvasCapture setupCapture = stableCanvas(panel, setupModel,
                    false, phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
            final BufferedImage setupImage = setupCapture.image();
            result.put("setup_render_verification", setupCapture.verification());

            final ReviewViewModel preparedModel = latestModel.get();
            if (hasStackedPieceFit || preparedModel.reviewState().content()
                    .hasStackedPieceFit()) {
                warnings.add("Two separated tissue pieces are fitted independently; a single continuous Border fit is unavailable for this preview.");
                result.put("status", "setup_only");
                result.put("border_status", "border_unavailable");
                result.put("border", mapOf(
                        "status", "border_unavailable",
                        "reason", "disjoined_or_stacked_tissue_support",
                        "solver_invoked", false,
                        "apply_called", false));
                writeOverlay(output, setupImage, result);
                result.put("failed_phase", null);
                return writeResult(output, result, 0);
            }

            if (shapeNeedsChoice || preparedModel.needsSectionShapeChoice()) {
                warnings.add("The production workflow requires an explicit section-shape choice before Border fitting.");
                result.put("status", "setup_only");
                result.put("border_status", "border_unavailable");
                result.put("border", mapOf(
                        "status", "border_unavailable",
                        "reason", "section_shape_choice_required",
                        "solver_invoked", false,
                        "apply_called", false));
                writeOverlay(output, setupImage, result);
                result.put("failed_phase", null);
                return writeResult(output, result, 0);
            }

            phase = "prepare_border_draft";
            onEdt(() -> {
                createdPanel.previewBorderForNewSection();
                return null;
            });
            final BoundaryWarpViewState preparedBorder = awaitBorderDraft(
                    controller, phaseTimeout(overallDeadline, BORDER_TIMEOUT_NANOS));
            result.put("border_draft", borderDraftSummary(preparedBorder));
            if (!allCandidatesComplete(preparedBorder)
                    && !preparedBorder.previewFailed()
                    && !controller.canCalculateBoundaryWarp()) {
                warnings.add(preparedBorder.message().orElse(
                        "The production Border matcher did not produce enough distributed matches to calculate a preview."));
                result.put("status", "failed");
                result.put("border_status", "failed");
                result.put("border", mapOf(
                        "status", "failed",
                        "reason", "border_draft_not_calculable",
                        "solver_invoked", false,
                        "apply_called", false));
                writeOverlay(output, setupImage, result);
                result.put("failed_phase", phase);
                return writeResult(output, result, 1);
            }

            phase = "calculate_unapplied_border_preview";
            BoundaryWarpViewState completedBorder = preparedBorder;
            if (!allCandidatesComplete(preparedBorder)
                    && !preparedBorder.previewFailed()) {
                controller.calculateBoundaryWarpPreview();
                completedBorder = awaitBorderResult(controller,
                        phaseTimeout(overallDeadline, BORDER_TIMEOUT_NANOS));
            }
            final boolean complete = allCandidatesComplete(completedBorder);
            final Map<String, Object> borderSummary = borderResultSummary(completedBorder);
            result.put("border", borderSummary);
            final List<String> solverWarnings = solverWarningSummary(completedBorder);
            result.put("solver_warning_summary", solverWarnings.isEmpty()
                    ? "No solver warning was reported; anatomical placement remains unassessed."
                    : String.join(" ", solverWarnings));
            warnings.addAll(solverWarnings);
            completedBorder.message().filter(message -> !complete)
                    .ifPresent(warnings::add);
            if (!complete) {
                result.put("status", "failed");
                result.put("border_status", "failed");
                final ReviewViewModel failedModel = awaitCurrentModel(latestModel,
                        controller.state().contentRevision(), completedBorder,
                        phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
                final CanvasCapture failedCapture = stableCanvas(panel,
                        failedModel, false,
                        phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
                result.put("render_verification", failedCapture.verification());
                writeOverlay(output, failedCapture.image(), result);
                result.put("failed_phase", phase);
                return writeResult(output, result, 1);
            }

            phase = "render_calculated_border_overlay";
            final ReviewViewModel borderModel = awaitCurrentModel(latestModel,
                    controller.state().contentRevision(), completedBorder,
                    phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
            final CanvasCapture afterCapture = stableCanvas(panel, borderModel,
                    true, phaseTimeout(overallDeadline, RENDER_TIMEOUT_NANOS));
            result.put("status", "preview_ready");
            result.put("border_status", "preview_ready");
            result.put("render_verification", afterCapture.verification());
            writeOverlay(output, afterCapture.image(), result);
            result.put("failed_phase", null);
            return writeResult(output, result, 0);
        } catch (final Throwable error) {
            result.put("status", "failed");
            result.put("border_status", "failed");
            result.put("failed_phase", phase);
            result.put("failure", mapOf(
                    "type", error.getClass().getName(),
                    "message", describe(error)));
            warnings.add("No alignment was accepted or saved.");
            System.err.println("Assistant border preview failed during "
                    + phase + ": " + describe(error));
            return writeResult(output, result, 1);
        } finally {
            final SwingReviewPanel closingPanel = panel;
            if (closingPanel != null) {
                try { onEdt(() -> { closingPanel.canvas().dispose(); return null; }); }
                catch (final Exception ignored) { }
            }
            if (controller != null) {
                try { controller.close(); }
                catch (final RuntimeException ignored) { }
            }
            if (source != null) {
                try { source.close(); }
                catch (final RuntimeException ignored) { }
            }
        }
    }

    private static SourceOpen openSource(final Path path) throws Exception {
        if (!Files.isRegularFile(path)) {
            throw new IOException("TIFF is missing or is not a regular file: " + path);
        }
        final int count;
        final int resolutions;
        try (ImageReader reader = new ImageReader()) {
            reader.setId(path.toString());
            count = reader.getSeriesCount();
            if (count == 1) {
                reader.setSeries(0);
                resolutions = reader.getResolutionCount();
            } else {
                resolutions = -1;
            }
        }
        if (count != 1) {
            throw new IOException("Prepared TIFF contains " + count
                    + " Bio-Formats series. Extract one section to a single-series TIFF before previewing.");
        }
        if (resolutions != 1) {
            throw new IOException("Prepared TIFF contains " + resolutions
                    + " resolutions or pyramid levels. Export one native-resolution TIFF before previewing.");
        }
        final ImporterOptions options = new ImporterOptions();
        options.setId(path.toString());
        options.setOpenAllSeries(false);
        options.setAutoscale(false);
        options.setSeriesOn(0, true);
        final ImagePlus[] images = BF.openImagePlus(options);
        if (images.length != 1) {
            for (final ImagePlus image : images) image.close();
            throw new IllegalStateException("Expected one selected TIFF series; got " + images.length);
        }
        return new SourceOpen(images[0], 0, count, resolutions);
    }

    private static Path atlasCacheRoot(final Path supplied) {
        final Path path = supplied.toAbsolutePath().normalize();
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!path.getFileName().toString().equals("manifest.json")) {
                throw new IllegalArgumentException(
                        "Atlas file must be the verified cache's manifest.json: " + path);
            }
            return path.getParent();
        }
        return path;
    }

    private static int positiveInt(final String value, final String name) {
        final int parsed = Integer.parseInt(value);
        if (parsed < 1) throw new IllegalArgumentException(name + " must be 1-based and positive");
        return parsed;
    }

    private static void awaitAtlasPlane(
            final AtomicReference<ReviewViewModel> latestModel,
            final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            final ReviewViewModel model = latestModel.get();
            if (model != null && !model.atlasPlaneLoading()) {
                if (model.atlasPlaneError().isPresent()) {
                    throw new IllegalStateException("Atlas plane load failed: "
                            + model.atlasPlaneError().orElseThrow());
                }
                if (model.atlasPlane().isPresent()) return;
            }
            flushEdt();
            Thread.sleep(50);
        }
        throw new IllegalStateException("Timed out waiting for the production atlas plane");
    }

    private static void awaitSetupFit(
            final ReviewController controller, final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            if (!controller.setupFitRunning()) return;
            flushEdt();
            Thread.sleep(75);
        }
        controller.cancelSetupAutoFit();
        throw new IllegalStateException("Timed out waiting for the production Setup fit");
    }

    private static long phaseTimeout(
            final long overallDeadline, final long maximumPhaseNanos) {
        return Math.max(0, Math.min(maximumPhaseNanos,
                overallDeadline - System.nanoTime()));
    }

    private static ReviewViewModel awaitCurrentModel(
            final AtomicReference<ReviewViewModel> latestModel,
            final long contentRevision,
            final BoundaryWarpViewState expectedBorder,
            final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            final ReviewViewModel model = latestModel.get();
            if (model != null
                    && model.reviewState().contentRevision() == contentRevision
                    && sameBorderState(expectedBorder, model.boundaryWarp())) {
                return model;
            }
            flushEdt();
            Thread.sleep(50);
        }
        throw new IllegalStateException(
                "Timed out waiting for the current review model to reach the canvas");
    }

    private static boolean sameBorderState(
            final BoundaryWarpViewState expected,
            final BoundaryWarpViewState actual) {
        if (expected.loading() != actual.loading()
                || expected.completePreview() != actual.completePreview()
                || expected.previewFailed() != actual.previewFailed()) return false;
        final List<BoundaryWarpSideState> expectedSides = List.of(
                expected.primary(), expected.secondary()).stream()
                .filter(side -> side.draft().isPresent()).toList();
        final List<BoundaryWarpSideState> actualSides = List.of(
                actual.primary(), actual.secondary()).stream()
                .filter(side -> side.draft().isPresent()).toList();
        if (expectedSides.size() != actualSides.size()) return false;
        for (final BoundaryWarpSideState expectedSide : expectedSides) {
            final var expectedRequest = expectedSide.draft().orElseThrow();
            final BoundaryWarpSideState actualSide = actualSides.stream()
                    .filter(side -> side.draft().orElseThrow().targetSide()
                            == expectedRequest.targetSide())
                    .findFirst().orElse(null);
            if (actualSide == null
                    || !BoundaryWarpSideState.draftHash(expectedRequest).equals(
                            BoundaryWarpSideState.draftHash(actualSide.draft().orElseThrow()))
                    || !expectedSide.safetyReport().equals(actualSide.safetyReport())) {
                return false;
            }
            if (expectedSide.candidate().isPresent()) {
                if (actualSide.candidate().isEmpty()
                        || !expectedSide.candidate().orElseThrow().inputHash().equals(
                                actualSide.candidate().orElseThrow().inputHash())) return false;
            } else if (actualSide.candidate().isPresent()) {
                return false;
            }
        }
        return true;
    }

    private static BoundaryWarpViewState awaitBorderDraft(
            final ReviewController controller, final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            final BoundaryWarpViewState state = controller.boundaryWarpState();
            if (!state.loading() && !state.drafts().isEmpty()) return state;
            if (!state.loading() && state.drafts().isEmpty()
                    && state.message().isPresent()) return state;
            flushEdt();
            Thread.sleep(75);
        }
        if (controller.boundaryWarpState().loading()) {
            controller.stopBoundaryWarpCalculation();
        }
        throw new IllegalStateException("Timed out waiting for the production Border draft");
    }

    private static BoundaryWarpViewState awaitBorderResult(
            final ReviewController controller, final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        boolean sawLoading = false;
        int settledWithoutCandidate = 0;
        while (System.nanoTime() < deadline) {
            final BoundaryWarpViewState state = controller.boundaryWarpState();
            sawLoading |= state.loading();
            if (!state.loading() && (state.completePreview() || state.previewFailed())) return state;
            if (!state.loading() && allDraftsHaveCandidates(state)) return state;
            if (sawLoading && !state.loading()) {
                if (++settledWithoutCandidate >= 3) return state;
            } else if (state.loading()) {
                settledWithoutCandidate = 0;
            }
            flushEdt();
            Thread.sleep(100);
        }
        if (controller.boundaryWarpState().loading()) {
            controller.stopBoundaryWarpCalculation();
        }
        throw new IllegalStateException("Timed out waiting for the production Border preview");
    }

    private static boolean allDraftsHaveCandidates(final BoundaryWarpViewState state) {
        final List<BoundaryWarpSideState> drafted = List.of(state.primary(), state.secondary())
                .stream().filter(side -> side.draft().isPresent()).toList();
        return !drafted.isEmpty()
                && drafted.stream().allMatch(side -> side.candidate().isPresent());
    }

    private static boolean allCandidatesComplete(final BoundaryWarpViewState state) {
        final List<BoundaryWarpSideState> drafted = List.of(state.primary(), state.secondary())
                .stream().filter(side -> side.draft().isPresent()).toList();
        return state.completePreview() && !drafted.isEmpty()
                && drafted.stream().allMatch(side -> side.candidate()
                        .map(BoundaryWarpCandidate::completesRequestedWarp).orElse(false));
    }

    private static void prepareCanvas(final SwingReviewPanel panel) throws Exception {
        onEdt(() -> {
            final ReviewCanvas canvas = panel.canvas();
            canvas.setSize(CANVAS_WIDTH, CANVAS_HEIGHT);
            canvas.doLayout();
            canvas.fitTissueView();
            return null;
        });
    }

    /** Captures only after the pinned renderer confirms the current overlay is installed. */
    private static CanvasCapture stableCanvas(
            final SwingReviewPanel panel,
            final ReviewViewModel expectedModel,
            final boolean requireBorderGhost,
            final long timeoutNanos) throws Exception {
        final long deadline = System.nanoTime() + timeoutNanos;
        String previousHash = null;
        int stableSamples = 0;
        BufferedImage last = null;
        CanvasRenderObservation observation = null;
        while (System.nanoTime() < deadline) {
            observation = inspectCanvas(panel, expectedModel, requireBorderGhost);
            if (observation.ready()) {
                last = snapshotCanvas(panel);
                final String hash = imageHash(last);
                if (hash.equals(previousHash)) stableSamples++;
                else stableSamples = 0;
                if (stableSamples >= 2) {
                    return new CanvasCapture(last, observation.asMap());
                }
                previousHash = hash;
            } else {
                stableSamples = 0;
                previousHash = null;
            }
            flushEdt();
            Thread.sleep(300);
        }
        throw new IllegalStateException("The production canvas did not install the requested render state before timeout: "
                + (observation == null ? "no observation" : observation.asMap()));
    }

    /**
     * Compatibility probe for the exact pinned ReviewCanvas build. The plugin
     * exposes no public render-completion callback, so fail closed if these
     * five lifecycle fields change in a later build.
     */
    private static CanvasRenderObservation inspectCanvas(
            final SwingReviewPanel panel,
            final ReviewViewModel expectedModel,
            final boolean requireBorderGhost) throws Exception {
        return onEdt(() -> {
            final ReviewCanvas canvas = panel.canvas();
            final Object canvasModel = readPinnedCanvasField(canvas, "model");
            final Object requestedKey = readPinnedCanvasField(canvas, "requestedRenderKey");
            final Object installedKey = readPinnedCanvasField(canvas, "installedRenderKey");
            final Object overlayValue = readPinnedCanvasField(canvas, "overlayImage");
            final Object ghostValue = readPinnedCanvasField(canvas, "boundaryWarpGhostImage");
            final boolean modelMatches = canvasModel == expectedModel;
            final boolean renderKeyMatches = requestedKey != null
                    && requestedKey.equals(installedKey);
            final boolean atlasOverlayPresent = overlayValue instanceof BufferedImage;
            final boolean borderCandidateModelComplete = allCandidatesComplete(
                    expectedModel.boundaryWarp());
            final boolean borderGhostPresent = ghostValue instanceof BufferedImage;
            final List<String> candidateInputHashes = List.of(
                    expectedModel.boundaryWarp().primary(),
                    expectedModel.boundaryWarp().secondary()).stream()
                    .flatMap(side -> side.candidate().stream())
                    .map(BoundaryWarpCandidate::inputHash).toList();
            final boolean ready = modelMatches && renderKeyMatches
                    && atlasOverlayPresent
                    && (!requireBorderGhost || borderCandidateModelComplete
                            && borderGhostPresent);
            return new CanvasRenderObservation(
                    ready, modelMatches, renderKeyMatches, atlasOverlayPresent,
                    borderCandidateModelComplete, borderGhostPresent,
                    expectedModel.reviewState().contentRevision(),
                    expectedModel.coronalLevel(), candidateInputHashes,
                    requestedKey == null ? null : requestedKey.toString(),
                    installedKey == null ? null : installedKey.toString());
        });
    }

    private static Object readPinnedCanvasField(
            final ReviewCanvas canvas, final String fieldName) throws Exception {
        try {
            final Field field = ReviewCanvas.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(canvas);
        } catch (final ReflectiveOperationException | RuntimeException error) {
            throw new IllegalStateException("Pinned ReviewCanvas render probe cannot read "
                    + fieldName + "; compile this bridge against the matching AtlasAlign plugin build", error);
        }
    }

    private record CanvasRenderObservation(
            boolean ready,
            boolean canvasModelMatchesCurrentReview,
            boolean requestedRenderInstalled,
            boolean atlasOverlayImagePresent,
            boolean borderCandidateModelComplete,
            boolean borderGhostImagePresent,
            long contentRevision,
            int selectedLevel,
            List<String> candidateInputHashes,
            String requestedRenderKey,
            String installedRenderKey) {
        private Map<String, Object> asMap() {
            return mapOf(
                    "canvas_model_matches_current_review", canvasModelMatchesCurrentReview,
                    "requested_render_installed", requestedRenderInstalled,
                    "atlas_overlay_image_present", atlasOverlayImagePresent,
                    "border_candidate_model_complete", borderCandidateModelComplete,
                    "border_ghost_image_present", borderGhostImagePresent,
                    "content_revision", contentRevision,
                    "selected_level", selectedLevel,
                    "candidate_input_hashes", candidateInputHashes,
                    "requested_render_key", requestedRenderKey,
                    "installed_render_key", installedRenderKey,
                    "probe_scope", "exact pinned ReviewCanvas lifecycle fields");
        }
    }

    private record CanvasCapture(
            BufferedImage image, Map<String, Object> verification) { }

    private static BufferedImage snapshotCanvas(final SwingReviewPanel panel)
            throws Exception {
        return onEdt(() -> {
            final ReviewCanvas canvas = panel.canvas();
            final BufferedImage image = new BufferedImage(CANVAS_WIDTH,
                    CANVAS_HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
            final Graphics2D graphics = image.createGraphics();
            try {
                graphics.setColor(canvas.getBackground() == null
                        ? Color.DARK_GRAY : canvas.getBackground());
                graphics.fillRect(0, 0, CANVAS_WIDTH, CANVAS_HEIGHT);
                canvas.printAll(graphics);
            } finally {
                graphics.dispose();
            }
            return image;
        });
    }

    private static void writeOverlay(
            final Path output, final BufferedImage image,
            final Map<String, Object> result) throws IOException {
        final Path target = output.resolve("overlay.png");
        if (!ImageIO.write(image, "png", target.toFile())) {
            throw new IOException("No PNG writer is available");
        }
        result.put("overlay", target.toAbsolutePath().normalize().toString());
        result.put("overlay_size", mapOf("width", image.getWidth(), "height", image.getHeight()));
        result.put("overlay_renderer", "production SwingReviewPanel / ReviewCanvas offscreen paint");
        final Object borderStatus = result.get("border_status");
        final String role = "border_unavailable".equals(borderStatus)
                ? "setup placement preview; no Border candidate"
                : "preview_ready".equals(borderStatus)
                        ? "unapplied Border preview with original tissue image"
                        : "diagnostic last stable canvas image; Border preview not confirmed";
        result.put("overlay_role", role);
    }

    private static Map<String, Object> borderDraftSummary(
            final BoundaryWarpViewState state) {
        final List<Map<String, Object>> sides = new ArrayList<>();
        for (final BoundaryWarpSideState side : List.of(state.primary(), state.secondary())) {
            if (side.draft().isEmpty()) continue;
            final var request = side.draft().orElseThrow();
            final long included = request.matches().stream()
                    .filter(org.atlasalign.application.manual.BoundaryFitMatch::included).count();
            sides.add(mapOf("atlas_side", request.targetSide().name(),
                    "match_count", request.matches().size(),
                    "included_matches", included,
                    "excluded_matches", request.matches().size() - included));
        }
        return mapOf("status", state.loading() ? "preparing" : sides.isEmpty()
                ? "unavailable" : "prepared",
                "sides", sides,
                "message", state.message().orElse(null));
    }

    private static Map<String, Object> borderResultSummary(
            final BoundaryWarpViewState state) {
        final List<Map<String, Object>> sides = new ArrayList<>();
        for (final BoundaryWarpSideState side : List.of(state.primary(), state.secondary())) {
            if (side.draft().isEmpty()) continue;
            final var request = side.draft().orElseThrow();
            final Map<String, Object> item = new LinkedHashMap<>();
            item.put("atlas_side", request.targetSide().name());
            item.put("match_count", request.matches().size());
            item.put("included_matches", request.matches().stream()
                    .filter(org.atlasalign.application.manual.BoundaryFitMatch::included).count());
            item.put("excluded_matches", request.matches().stream()
                    .filter(match -> !match.included()).count());
            side.candidate().ifPresent(candidate -> item.putAll(candidateSummary(candidate)));
            side.safetyReport().ifPresent(report -> item.put("safety_report", safetyReport(report)));
            sides.add(item);
        }
        return mapOf("status", allCandidatesComplete(state) ? "preview_ready"
                        : state.previewFailed() ? "failed" : "incomplete",
                "complete_preview", allCandidatesComplete(state),
                "preview_failed", state.previewFailed(),
                "apply_called", false,
                "warp_installed", false,
                "state_message", state.message().orElse(null),
                "sides", sides);
    }

    private static List<String> solverWarningSummary(
            final BoundaryWarpViewState state) {
        final List<String> warnings = new ArrayList<>();
        for (final BoundaryWarpSideState side : List.of(state.primary(), state.secondary())) {
            final String sideName = side.draft().map(request -> request.targetSide().name())
                    .orElse("unknown side");
            side.candidate().ifPresent(candidate -> candidate.validatedWarp()
                    .distortionWarnings().forEach(warning -> warnings.add(
                            "Atlas " + sideName + " solver warning: " + warning)));
            side.safetyReport().ifPresent(report -> warnings.add(
                    "Atlas " + sideName + " safety warning: " + report.detail()));
        }
        return List.copyOf(warnings);
    }

    private static Map<String, Object> candidateSummary(
            final BoundaryWarpCandidate candidate) {
        double maximumEndpointResidual = 0;
        for (final var match : candidate.matches()) {
            if (!match.included()) continue;
            final var sourcePoint = candidate.request().baselineFor(match.id()).sourcePoint();
            final var mapped = candidate.validatedWarp().apply(
                    candidate.request().targetSide(), sourcePoint);
            maximumEndpointResidual = Math.max(maximumEndpointResidual,
                    Math.hypot(mapped.x() - match.tissuePreviewPoint().x(),
                            mapped.y() - match.tissuePreviewPoint().y()));
        }
        final List<String> distortionWarnings = candidate.validatedWarp()
                .distortionWarnings().stream().map(Object::toString).toList();
        return mapOf("candidate_status", candidate.completesRequestedWarp()
                        ? "complete" : "partial",
                "safe_step_fraction", candidate.safeStepFraction(),
                "maximum_endpoint_residual_px", maximumEndpointResidual,
                "residual_scope", "included border endpoints only; this does not measure interior anatomy",
                "solver_revision", candidate.solverRevision(),
                "candidate_input_hash", candidate.inputHash(),
                "distortion_warnings", distortionWarnings,
                "limiting_safety_report", candidate.limitingSafetyReport()
                        .map(AssistantBorderPreview::safetyReport).orElse(null));
    }

    private static Map<String, Object> safetyReport(
            final org.atlasalign.application.manual.ManualWarpSafetyReport report) {
        return mapOf("gate", report.gate().toString(),
                "measured_value", report.measuredValue().isPresent()
                        ? report.measuredValue().getAsDouble() : null,
                "threshold", report.threshold().isPresent()
                        ? report.threshold().getAsDouble() : null,
                "affected_side", report.affectedSide().map(Enum::name).orElse(null),
                "location", report.meshLocation().map(point -> mapOf(
                        "x", point.x(), "y", point.y())).orElse(null),
                "detail", report.detail());
    }

    private static int writeResult(
            final Path output, final Map<String, Object> result,
            final int exitCode) {
        try {
            Files.writeString(output.resolve("result.json"), toJson(result) + "\n");
        } catch (final IOException error) {
            System.err.println("Could not write result.json: " + describe(error));
            return 1;
        }
        System.out.println("Assistant border preview: " + result.get("status")
                + " AP0=" + result.get("selected_level")
                + " shape=" + result.get("inferred_shape"));
        return exitCode;
    }

    private static void flushEdt() throws Exception {
        onEdt(() -> null);
    }

    private static <T> T onEdt(final java.util.concurrent.Callable<T> action)
            throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return action.call();
        final AtomicReference<T> value = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try { value.set(action.call()); }
            catch (final Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) {
            final Throwable error = failure.get();
            if (error instanceof Exception exception) throw exception;
            if (error instanceof Error fatal) throw fatal;
            throw new IllegalStateException(error);
        }
        return value.get();
    }

    private static String imageHash(final BufferedImage image) throws Exception {
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        final int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(),
                null, 0, image.getWidth());
        final java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(pixels.length * Integer.BYTES);
        for (final int pixel : pixels) bytes.putInt(pixel);
        return java.util.HexFormat.of().formatHex(digest.digest(bytes.array()));
    }

    private static String describe(final Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        final String message = current.getMessage();
        return current.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static Map<String, Object> mapOf(final Object... entries) {
        if (entries.length % 2 != 0) throw new IllegalArgumentException("Map needs key/value pairs");
        final Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            map.put(String.valueOf(entries[index]), entries[index + 1]);
        }
        return map;
    }

    private static String toJson(final Object value) {
        if (value == null) return "null";
        if (value instanceof String string) return quote(string);
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            final List<String> items = new ArrayList<>();
            for (final Map.Entry<?, ?> entry : map.entrySet()) {
                items.add(quote(String.valueOf(entry.getKey())) + ":" + toJson(entry.getValue()));
            }
            return "{" + String.join(",", items) + "}";
        }
        if (value instanceof Iterable<?> values) {
            final List<String> items = new ArrayList<>();
            for (final Object item : values) items.add(toJson(item));
            return "[" + String.join(",", items) + "]";
        }
        return quote(value.toString());
    }

    private static String quote(final String value) {
        final StringBuilder escaped = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            final char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character));
                    else escaped.append(character);
                }
            }
        }
        return escaped.append('"').toString();
    }

    private record SourceOpen(
            ImagePlus image, int seriesIndex, int seriesCount, int resolutionCount) { }
}
