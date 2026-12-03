package org.atlasalign.plugin;

import ij.ImagePlus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.RegistrationObjectiveMode;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.ReviewWorkflowMode;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.atlas.AtlasRepository;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.batch.BatchLaunchSettings;
import org.atlasalign.plugin.review.ReviewController;
import org.atlasalign.plugin.review.ReviewPreview;
import org.atlasalign.plugin.review.ReviewView;
import org.atlasalign.plugin.review.ReviewViewModel;

/** Private placement used to propose regional masks. Never saves or accepts the section alignment. */
public final class RegionalCountAlignment {
    private RegionalCountAlignment() {}

    public static ReviewController prepare(ImagePlus crop, RegistrationInput input, int level,
            BatchLaunchSettings settings, byte[] checkpoint, BooleanSupplier cancelled,
            Consumer<String> progress) throws IOException {
        ensureRunning(cancelled);
        Path atlas = settings.atlasCacheDirectory().toPath();
        ReviewController controller;
        if (checkpoint != null) {
            progress.accept("Opening saved alignment");
            controller = OpenReviewProjectCommand.prepare(checkpoint, crop, atlas, true).controller();
        } else {
            progress.accept("Finding atlas level and placement");
            var launch = ReviewAlignmentCommand.prepareAutomaticSection(crop, input, settings.maximumPreviewDimension(),
                    level, atlas, settings.deepSliceRuntimeDirectory().toPath(),
                    settings.deepSliceWorkDirectory().toPath(), settings.useLocalDeepSlice());
            controller = new ReviewController(launch.session(), ReviewPreview.copyOf(launch.safePreview().preview()),
                    launch.atlasPlaneSource(), () -> new ReviewAcceptanceVerification(
                            new ImagePlusSourceImage(crop).snapshot(),
                            ReviewAlignmentCommand.provenance(new AtlasRepository().openAllenMouse25um(atlas))),
                    Runnable::run, Runnable::run);
            controller.initializeImageScope(input);
        }
        try {
            var view = new PlacementView();
            controller.attach(view);
            ensureRunning(cancelled);
            if (view.model == null || view.model.atlasPlane().isEmpty())
                throw new IOException(view.problem("Atlas plane unavailable for this section"));
            if (view.model.needsSectionShapeChoice() && !controller.isAccepted())
                throw new IOException("Choose the section shape in Align and confirm the placement before counting.");
            if (view.model.reviewState().basis().proposal().objectiveMode() == RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE
                    && !controller.isAccepted())
                throw new IOException("Only the outer tissue outline could be placed. Check the hippocampus and dentate granule layer, then accept and save the alignment.");
            var initialPlane = view.model.reviewState().basis().initialPlaneProposal().orElse(null);
            if (!controller.isAccepted() && initialPlane != null && initialPlane.fallbackReason().isPresent())
                throw new IOException("Check the atlas level in Align and save the accepted placement. "
                        + initialPlane.fallbackMessage().orElse("Automatic level selection was unavailable."));
            if (checkpoint == null) {
                if (!view.model.orientation().confirmed()
                        || view.model.reviewState().content().reviewedTissueSupport().isEmpty())
                    throw new IOException("Check the section shape and placement in Align, then prepare counts again.");
                var side = HalfFitSideSuggestion.atlasSideFor(view.model.geometry(),
                        view.model.orientation(), view.model.observedHemisphere());
                if (view.model.reviewState().content().reviewSectionMode() == ReviewSectionMode.HALF && side.isEmpty())
                    throw new IOException("Choose the visible half in Align, then prepare counts again.");
                if (!view.model.reviewState().content().hasStackedPieceFit()) {
                    progress.accept("Fitting the atlas border");
                    if (controller.state().content().workflowMode() == ReviewWorkflowMode.AUTOMATIC_REVIEW)
                        controller.enterManualRefinement();
                    controller.previewBoundaryWarpOnEntry(side.orElse(AtlasSide.LEFT), 24,
                            controller.boundaryWarpOppositeRemnantIncluded());
                    ensureRunning(cancelled);
                    if (!controller.canApplyBoundaryWarp())
                        throw new IOException(view.problem(controller.boundaryWarpState().message()
                                .orElse("Check the border in Align, then prepare counts again.")));
                    // The candidate is installed only in this detached controller. The batch review and its
                    // saved alignment remain separate until the reviewer acts in the normal Align window.
                    controller.applyBoundaryWarp();
                }
            }
            ensureRunning(cancelled);
            return controller;
        } catch (IOException | RuntimeException failure) {
            controller.close();
            throw failure;
        }
    }

    private static void ensureRunning(BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new IOException("Regional count preparation cancelled");
    }

    private static final class PlacementView implements ReviewView {
        private ReviewViewModel model;
        private String error;

        public void render(ReviewViewModel model) { this.model = model; }
        public void showError(String title, String detail) { error = title + " — " + detail; }
        public void reviewClosed() {}
        String problem(String fallback) {
            if (error != null) return error;
            return model == null ? fallback : model.atlasPlaneError().orElse(fallback);
        }
    }
}
