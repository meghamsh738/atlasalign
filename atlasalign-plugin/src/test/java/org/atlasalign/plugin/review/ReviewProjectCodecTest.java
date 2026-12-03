package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Optional;
import org.atlasalign.application.*;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.*;
import org.atlasalign.application.manual.BoundaryFitMatchOrigin;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.project.ReviewBorderDraftSnapshot;
import org.atlasalign.plugin.project.*;
import org.junit.jupiter.api.Test;

class ReviewProjectCodecTest {
    @Test
    void bulkLegacyDraftImportIsAtomicAndTreatsRecoveredTargetsAsManual() {
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissueMask()));
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        try {
            controller.attach(new SwingReviewPanel(controller));
            controller.startBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT, 8, false);
            final var left = controller.boundaryWarpState().primary().draft().orElseThrow();
            final var right = controller.boundaryWarpState().secondary().draft().orElseThrow();
            final var recoveredLeft = left.matches().stream().map(match ->
                    new org.atlasalign.application.manual.BoundaryFitMatch(match.id(),
                            match.atlasPreviewPoint(),
                            new Point2D(match.tissuePreviewPoint().x() + .1,
                                    match.tissuePreviewPoint().y()),
                            BoundaryFitMatchOrigin.AUTO_SUGGESTED, match.included())).toList();
            final var recoveredRight = right.matches();
            final var before = controller.boundaryWarpState();
            final var invalidRight = new java.util.ArrayList<>(recoveredRight);
            final var invalid = invalidRight.get(0);
            invalidRight.set(0, new org.atlasalign.application.manual.BoundaryFitMatch(
                    invalid.id(), invalid.atlasPreviewPoint(), new Point2D(-1, -1),
                    BoundaryFitMatchOrigin.AUTO_SUGGESTED, true));
            assertThrows(IllegalArgumentException.class, () -> controller.importLegacyBoundaryWarpDrafts(
                    java.util.Map.of(ManualHemisphereWarp2D.AtlasSide.LEFT, recoveredLeft,
                            ManualHemisphereWarp2D.AtlasSide.RIGHT, invalidRight)));
            assertEquals(before, controller.boundaryWarpState(),
                    "A bad second side must not partially replace the first side");

            controller.importLegacyBoundaryWarpDrafts(java.util.Map.of(
                    ManualHemisphereWarp2D.AtlasSide.LEFT, recoveredLeft,
                    ManualHemisphereWarp2D.AtlasSide.RIGHT, recoveredRight));
            final var imported = controller.boundaryWarpState();
            assertTrue(imported.primary().dirty());
            assertTrue(imported.secondary().dirty());
            assertTrue(imported.primary().candidate().isEmpty());
            assertTrue(imported.primary().draft().orElseThrow().matches().stream()
                    .allMatch(match -> match.origin() == BoundaryFitMatchOrigin.USER_PLACED));
            assertEquals(imported.primary().draft().orElseThrow().matches().size(),
                    imported.primary().manuallyEditedTargetIds().size());
        } finally {
            controller.close();
        }
    }

    @Test
    void requestBasedLegacyImportPreservesBaselinesAndSourceControlIdentities() {
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissueMask()));
        final var controller = new ReviewController(new AlignmentReviewSession(basis),
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        try {
            controller.attach(new SwingReviewPanel(controller));
            controller.startBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT, 8, false);
            final var left = controller.boundaryWarpState().primary().draft().orElseThrow();
            final var right = controller.boundaryWarpState().secondary().draft().orElseThrow();
            final var recoveredLeftMatches = left.matches().stream().map(match ->
                    new org.atlasalign.application.manual.BoundaryFitMatch(match.id(),
                            match.atlasPreviewPoint(),
                            new Point2D(match.tissuePreviewPoint().x() + .125,
                                    match.tissuePreviewPoint().y()),
                            BoundaryFitMatchOrigin.AUTO_SUGGESTED, match.included())).toList();
            final var recoveredRightMatches = java.util.stream.IntStream.range(0, right.matches().size())
                    .mapToObj(index -> {
                        final var match = right.matches().get(index);
                        return index == 0
                                ? new org.atlasalign.application.manual.BoundaryFitMatch(match.id(),
                                        match.atlasPreviewPoint(), match.tissuePreviewPoint(),
                                        BoundaryFitMatchOrigin.DELETED, false)
                                : new org.atlasalign.application.manual.BoundaryFitMatch(match.id(),
                                        match.atlasPreviewPoint(), match.tissuePreviewPoint(),
                                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, match.included());
                    }).toList();
            final var recoveredLeft = left.withMatches(recoveredLeftMatches);
            final var recoveredRight = right.withMatches(recoveredRightMatches);

            controller.importLegacyBoundaryWarpDrafts(java.util.List.of(recoveredLeft, recoveredRight));

            final var imported = controller.boundaryWarpState();
            final var importedLeft = imported.primary();
            final var importedRight = imported.secondary();
            final var leftRequest = importedLeft.draft().orElseThrow();
            final var rightRequest = importedRight.draft().orElseThrow();
            assertEquals(recoveredLeft.baselinePoints(), leftRequest.baselinePoints());
            assertEquals(recoveredLeft.priorControls(), leftRequest.priorControls());
            assertEquals(recoveredLeft.precondition(), leftRequest.precondition());
            assertEquals(recoveredLeft.sourceHash(), leftRequest.sourceHash());
            assertEquals(recoveredLeft.atlasHash(), leftRequest.atlasHash());
            assertEquals(recoveredRight.baselinePoints(), rightRequest.baselinePoints());
            assertEquals(recoveredRight.priorControls(), rightRequest.priorControls());
            assertEquals(recoveredRight.precondition(), rightRequest.precondition());
            assertTrue(leftRequest.matches().stream().allMatch(match ->
                    match.origin() == BoundaryFitMatchOrigin.USER_PLACED));
            assertEquals(BoundaryFitMatchOrigin.DELETED, rightRequest.matches().get(0).origin());
            assertFalse(rightRequest.matches().get(0).included());
            assertTrue(rightRequest.matches().subList(1, rightRequest.matches().size()).stream()
                    .allMatch(match -> match.origin() == BoundaryFitMatchOrigin.USER_PLACED));
            assertEquals(java.util.Set.copyOf(left.matches().stream()
                    .map(org.atlasalign.application.manual.BoundaryFitMatch::id).toList()),
                    importedLeft.manuallyEditedTargetIds());
            assertEquals(java.util.Set.copyOf(right.matches().subList(1, right.matches().size()).stream()
                    .map(org.atlasalign.application.manual.BoundaryFitMatch::id).toList()),
                    importedRight.manuallyEditedTargetIds());
            assertTrue(importedLeft.candidate().isEmpty());
            assertTrue(importedRight.candidate().isEmpty());
        } finally {
            controller.close();
        }
    }

    @Test
    void bothBorderDraftsRoundTripAndReopenDirtyWithoutCalculatedPreview() {
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80,
                        tissueMask()));
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        try {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            controller.startBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT, 8, false);
            final var left = controller.boundaryWarpState().primary().draft().orElseThrow();
            final var right = controller.boundaryWarpState().secondary().draft().orElseThrow();
            final String manualId = left.matches().get(0).id();
            controller.completeBoundaryWarpMatch(manualId,
                    left.matches().get(0).tissuePreviewPoint());
            final String excludedId = right.matches().get(0).id();
            final String deletedId = right.matches().get(1).id();
            controller.setBoundaryWarpMatchIncluded(excludedId, false);
            controller.removeBoundaryWarpMatch(deletedId);

            final var project = createProject(session, controller);
            final var codec = new ReviewProjectCodec();
            final var restoredProject = codec.decode(codec.encode(project));
            assertEquals(project.source(), restoredProject.source());
            assertEquals(project.atlasCacheDirectory(), restoredProject.atlasCacheDirectory());
            assertEquals(project.alignment(), restoredProject.alignment());
            assertEquals(project.registrationInput(), restoredProject.registrationInput());
            assertEquals(project.displaySettings(), restoredProject.displaySettings());
            assertEquals(project.exportSelection(), restoredProject.exportSelection());
            assertEquals(project.rois(), restoredProject.rois());
            assertEquals(project.ui(), restoredProject.ui());
            assertEquals(project.parentSource(), restoredProject.parentSource());
            final var savedDraft = restoredProject.borderDraft().orElseThrow();
            assertEquals(2, savedDraft.active().orElseThrow().primary().stream().count()
                    + savedDraft.active().orElseThrow().secondary().stream().count());
            final var savedLeft = savedDraft.active().orElseThrow().primary().orElseThrow();
            final var savedRight = savedDraft.active().orElseThrow().secondary().orElseThrow();
            final var authoredLeft = project.borderDraft().orElseThrow().active().orElseThrow()
                    .primary().orElseThrow().request();
            final var authoredRight = project.borderDraft().orElseThrow().active().orElseThrow()
                    .secondary().orElseThrow().request();
            assertEquals(authoredLeft.matches(), savedLeft.request().matches(),
                    "point IDs, endpoint values, inclusion and released state must round trip exactly");
            assertEquals(authoredLeft.baselinePoints(), savedLeft.request().baselinePoints());
            assertEquals(authoredRight.matches(), savedRight.request().matches());
            assertEquals(authoredRight.baselinePoints(), savedRight.request().baselinePoints());
            assertEquals(authoredLeft.precondition(), savedLeft.request().precondition());
            assertEquals(authoredRight.precondition(), savedRight.request().precondition());
            assertEquals(java.util.Set.of(manualId), savedLeft.manuallyEditedTargetIds());
            assertTrue(savedRight.request().matches().stream().anyMatch(match ->
                    match.id().equals(excludedId) && !match.included()
                            && match.origin() != BoundaryFitMatchOrigin.DELETED));
            assertTrue(savedRight.request().matches().stream().anyMatch(match ->
                    match.id().equals(deletedId) && !match.included()
                            && match.origin() == BoundaryFitMatchOrigin.DELETED));

            final var resumed = AlignmentReviewSession.restore(restoredProject.alignment(),
                    new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()));
            final var reopened = new ReviewController(resumed, ReviewPluginFixtures.preview(),
                    ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                    Runnable::run, Runnable::run);
            try {
                reopened.restoreBoundaryWarpDraft(savedDraft);
                final var state = reopened.boundaryWarpState();
                assertTrue(state.primary().dirty());
                assertTrue(state.secondary().dirty());
                assertTrue(state.primary().preview().isEmpty());
                assertTrue(state.secondary().preview().isEmpty());
                assertTrue(state.primary().candidate().isEmpty());
                assertTrue(state.secondary().candidate().isEmpty());
                final var reopenedLeft = state.primary().draft().orElseThrow();
                final var reopenedRight = state.secondary().draft().orElseThrow();
                assertEquals(savedLeft.request().matches(), reopenedLeft.matches());
                assertEquals(savedLeft.request().baselinePoints(), reopenedLeft.baselinePoints());
                assertEquals(savedRight.request().matches(), reopenedRight.matches());
                assertEquals(savedRight.request().baselinePoints(), reopenedRight.baselinePoints());
                assertEquals(savedLeft.request().precondition(), reopenedLeft.precondition());
                assertEquals(savedRight.request().precondition(), reopenedRight.precondition());
                assertEquals(java.util.Set.of(manualId), state.primary().manuallyEditedTargetIds());
                assertThrows(IllegalStateException.class, reopened::applyBoundaryWarp);
            } finally {
                reopened.close();
            }
        } finally {
            controller.close();
        }
    }

    @Test
    void v1ProjectWithoutBorderDraftRemainsReadable() throws Exception {
        final var session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final var metadata = session.state().basis().sourceSnapshot().metadata();
        final var input = new RegistrationInput(1, 1, 1);
        final var rois = new ReviewerRoiSession("Section", metadata.width(), metadata.height());
        final var project = new ReviewProject(new ReviewProject.SourceReference("source.tif", Optional.empty()),
                "/verified/atlas", session.checkpoint(), input, DisplaySettings.defaults(metadata, input),
                ExportSelection.allChannels(metadata, 1, 1), rois.snapshot(), ReviewUiState.defaults(), Optional.empty());
        final var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        final var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(
                new ReviewProjectCodec().encode(project));
        final var payload = (com.fasterxml.jackson.databind.node.ObjectNode) root.path("payload");
        payload.remove("borderDraft");
        root.put("schema", ReviewProjectCodec.LEGACY_SCHEMA);
        root.put("payloadSha256", ReviewProjectCodec.sha256(mapper.writeValueAsBytes(payload)));

        final var decoded = new ReviewProjectCodec().decode(mapper.writeValueAsBytes(root));
        assertTrue(decoded.borderDraft().isEmpty());
        assertEquals(project.alignment(), decoded.alignment());
    }

    @Test
    void staleBorderIdentityIsRejectedWithoutChangingControllerOrSavedBytes() {
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissueMask()));
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        try {
            controller.attach(new SwingReviewPanel(controller));
            controller.startBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT, 8, false);
            final var valid = controller.snapshotBoundaryWarpDraft().orElseThrow();
            final var set = valid.active().orElseThrow();
            final var side = set.primary().orElseThrow();
            final var stalePrecondition = new ManualWarpPrecondition(
                    side.request().precondition().previewDomainSha256(), "0".repeat(64),
                    side.request().precondition().reviewedSupportSha256(),
                    side.request().precondition().tissueClippingEnabled(),
                    side.request().precondition().halfAtlasCoverage(),
                    side.request().precondition().outlineWarpSha256(),
                    side.request().precondition().priorWarpSha256());
            final var request = side.request();
            final var staleRequest = new org.atlasalign.application.manual.BoundaryWarpRequest(
                    request.contentRevision(), request.targetSide(), request.orientation(),
                    request.sectionMode(), request.atlasBoundary(), request.tissueBoundary(),
                    request.matches(), request.baselinePoints(), request.priorControls(),
                    request.priorWarp(), request.mappedAtlasMidline(), request.previewWidth(),
                    request.previewHeight(), stalePrecondition, request.sourceHash(), request.atlasHash());
            final var stale = new ReviewBorderDraftSnapshot(valid.checkpointContentRevision(),
                    valid.sourceHash(), valid.atlasHash(), Optional.of(new ReviewBorderDraftSnapshot.DraftSet(
                            set.contentRevision(), Optional.of(new ReviewBorderDraftSnapshot.SideDraft(
                                    staleRequest, side.manuallyEditedTargetIds())), set.secondary())),
                    valid.previous(), valid.recheckSuggested());
            final var before = controller.boundaryWarpState();
            final byte[] savedBytes = new ReviewProjectCodec().encode(createProject(session, controller));
            assertThrows(RuntimeException.class, () -> controller.restoreBoundaryWarpDraft(stale));
            assertEquals(before, controller.boundaryWarpState());
            assertArrayEquals(savedBytes, new ReviewProjectCodec().encode(createProject(session, controller)));
        } finally {
            controller.close();
        }
    }

    @Test
    void halfSectionAtlasDraftRoundTripsWithVisibleSideAndAcceptanceStillPending() {
        final var support = org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissueMask());
        final var fixture = ReviewPluginFixtures.scaledAtlasBasisWithMask(SectionGeometry.IMAGE_LEFT_HALF, support);
        final var original = fixture.proposal();
        final var level = new AllenCoronalLevel(312);
        final var fit = new BaselineRegistrationProposal(level, original.geometry(), original.similarity(),
                original.affine(), RegistrationObjectiveMode.HALF_SECTION_ATLAS_MATCH, 0.90, 0.92);
        final var plane = InitialPlaneProposal.halfSectionAtlasMatch(level);
        final var eligibility = AutomaticAlignmentEligibility.evaluate(plane, fit.geometry().geometry(),
                fixture.syntheticPixelPolicy(), Optional.empty(), fixture.previewDimensions());
        final var detected = fixture.segmentation().orElseThrow();
        assertFalse(detected.withHalfAtlasGeometryAudit(SectionGeometry.IMAGE_LEFT_HALF)
                .halfAtlasGeometryWasUncertain());
        final var tissue = detected.withLowSignalSectionEnvelope(support)
                .withHalfAtlasGeometryAudit(SectionGeometry.PARTIAL_OR_DAMAGED);
        final var basis = new AlignmentReviewBasis(fit, Optional.of(plane), Optional.of(tissue),
                fixture.sourceSnapshot(), fixture.atlas(), fixture.syntheticPixelPolicy(),
                Optional.empty(), fixture.previewDimensions(), Optional.empty(),
                AutomaticPlaneInitialization.from(plane, eligibility));
        final var session = AlignmentReviewSession.forNewReview(basis);
        final var verification = new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas());
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane, () -> verification, Runnable::run, Runnable::run);
        try {
            final var originalPlacement = session.state().effectiveAtlasToPreview();
            controller.attach(new SwingReviewPanel(controller));
            assertEquals(originalPlacement, session.state().effectiveAtlasToPreview());
            assertEquals(0, session.state().contentRevision());
            assertFalse(controller.setupFitRunning());
            final var codec = new ReviewProjectCodec();
            final var saved = codec.decode(codec.encode(createProject(session, controller)));
            final var reopened = AlignmentReviewSession.restore(saved.alignment(), verification);
            final var state = reopened.state();
            assertEquals(fit, state.basis().proposal());
            assertEquals(tissue, state.basis().segmentation().orElseThrow());
            final var confidence = new ReviewConfidenceEvaluator().evaluate(state);
            assertTrue(confidence.evidence().stream().anyMatch(item -> item.metric() == ConfidenceMetric.TISSUE_DAMAGE
                    && item.status() == ConfidenceEvidenceStatus.CAUTION));
            assertTrue(confidence.reasons().contains("Inspect the draft for tears or missing tissue."));
            assertEquals(plane, state.basis().initialPlaneProposal().orElseThrow());
            final String origin = SwingReviewPanel.initialProposalText(state.basis());
            assertTrue(origin.contains("Half-section atlas match"));
            assertFalse(origin.contains("fallback"));
            assertEquals(level, state.content().coronalLevel());
            assertEquals(ReviewSectionMode.HALF, state.content().reviewSectionMode());
            assertEquals(ObservedAnatomicalHemisphere.UNSURE, state.observedAnatomicalHemisphere());
            assertTrue(state.includesAtlasPoint(new Point2D(100, 50)));
            assertFalse(state.includesAtlasPoint(new Point2D(300, 50)));
            assertEquals(session.state().effectiveAtlasToPreview(), state.effectiveAtlasToPreview());
            assertEquals(ReviewAcceptanceBlockReason.LATERALITY_UNSURE,
                    assertThrows(ReviewAcceptanceException.class, () -> reopened.accept(() -> verification, true)).reason());
            reopened.apply(new ReviewEdit.EnterManualRefinement());
            reopened.apply(new ReviewEdit.SetObservedHemisphere(ObservedAnatomicalHemisphere.LEFT));
            assertEquals(ReviewAcceptanceBlockReason.WARNINGS_NOT_ACKNOWLEDGED,
                    assertThrows(ReviewAcceptanceException.class, () -> reopened.accept(() -> verification, false)).reason());
            assertTrue(reopened.acceptedAlignment().isEmpty());
        } finally {
            controller.close();
        }
    }

    @Test
    void fullSessionWithTissueClippingAndUnfinishedRoiRoundTripsWithoutInitialization() {
        final var session = AlignmentReviewSession.forNewReview(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        session.apply(new ReviewEdit.Translate(3, 2));
        final var metadata = session.state().basis().sourceSnapshot().metadata();
        final var input = new RegistrationInput(1, 1, 1);
        final var rois = new ReviewerRoiSession("Section", metadata.width(), metadata.height());
        rois.newPolygon("unfinished", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
        rois.addVertex(new Point2D(3, 4)); rois.addVertex(new Point2D(20, 6));
        final var project = new ReviewProject(new ReviewProject.SourceReference("source.tif", Optional.empty()),
                "/verified/atlas", session.checkpoint(), input, DisplaySettings.defaults(metadata, input),
                ExportSelection.allChannels(metadata, 1, 1), rois.snapshot(), ReviewUiState.defaults(), Optional.empty());
        final var codec = new ReviewProjectCodec();
        final byte[] saved = codec.encode(project);
        final var header = codec.header(saved);
        assertEquals(session.state().basis().sourceSnapshot(), header.sourceSnapshot());
        final var restored = codec.decode(saved);
        assertEquals(project, restored);
        final var resumed = AlignmentReviewSession.restore(restored.alignment(),
                new ReviewAcceptanceVerification(header.sourceSnapshot(), header.atlas()));
        assertEquals(session.state().content(), resumed.state().content());
        assertFalse(resumed.canUndo()); assertTrue(resumed.acceptedAlignment().isEmpty());
        final String json = new String(saved, java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(json.contains("@class")); assertFalse(json.contains("timeline"));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(json.replace("source.tif", "wrong.tif")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void v2MigrationSuppliesOnlyMetadataAndPreservesSavedDraftCoordinates() throws Exception {
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissueMask()));
        final var session = new AlignmentReviewSession(basis);
        try (final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run)) {
            controller.attach(new SwingReviewPanel(controller));
            controller.editBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT, 8, false);
            final var project = createProject(session, controller);
            final var codec = new ReviewProjectCodec();
            final var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            final var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(codec.encode(project));
            final var payload = root.required("payload");
            stripV3Metadata(payload);
            root.put("schema", ReviewProjectCodec.V2_SCHEMA);
            root.put("payloadSha256", ReviewProjectCodec.sha256(mapper.writeValueAsBytes(payload)));
            final var decoded = codec.decode(mapper.writeValueAsBytes(root));
            assertEquals(project.alignment(), decoded.alignment());
            final var before = project.borderDraft().orElseThrow().active().orElseThrow().primary().orElseThrow();
            final var after = decoded.borderDraft().orElseThrow().active().orElseThrow().primary().orElseThrow();
            assertEquals(before.request().matches(), after.request().matches());
            assertEquals(before.request().baselinePoints(), after.request().baselinePoints());
            assertEquals(before.request().precondition(), after.request().precondition());
            assertEquals("legacy-exterior", after.request().exteriorArcs().get(0).id());
            controller.cancelBoundaryWarp();
            controller.restoreBoundaryWarpDraft(decoded.borderDraft().orElseThrow());
            assertFalse(controller.canApplyBoundaryWarp());
            assertTrue(controller.boundaryWarpState().primary().dirty());
        }
    }

    private static void stripV3Metadata(final com.fasterxml.jackson.databind.JsonNode node) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            object.remove("setupPlacementMode");
            object.remove("flexibleAffine");
            object.remove("exteriorArcs");
            object.remove("matchArcIds");
        }
        for (final var child : node) stripV3Metadata(child);
    }

    @Test void aSavedV4WorkspaceReopensInTheOriginalFullReview() throws Exception {
        final var basis = ReviewPluginFixtures.scaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        try {
            final var codec = new ReviewProjectCodec();
            final var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            final var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(codec.encode(createProject(session, controller)));
            final var payload = root.required("payload");
            final var workspace = (com.fasterxml.jackson.databind.node.ObjectNode) payload.required("ui").required("workspace");
            workspace.remove(java.util.List.of("manualRegionMode", "manualRegionSide"));
            root.put("schema", ReviewProjectCodec.V4_SCHEMA);
            root.put("payloadSha256", ReviewProjectCodec.sha256(mapper.writeValueAsBytes(payload)));
            final var saved = codec.decode(mapper.writeValueAsBytes(root));
            assertFalse(saved.ui().workspace().manualRegionMode());
            assertEquals(org.atlasalign.application.roi.ReviewerRoiSide.LEFT, saved.ui().workspace().manualRegionSide());
        } finally { controller.close(); }
    }

    private static ReviewProject createProject(final AlignmentReviewSession session,
            final ReviewController controller) {
        final var metadata = session.state().basis().sourceSnapshot().metadata();
        final var input = new RegistrationInput(1, 1, 1);
        final var rois = new ReviewerRoiSession("Section", metadata.width(), metadata.height());
        return new ReviewProject(new ReviewProject.SourceReference("source.tif", Optional.empty()),
                "/verified/atlas", session.checkpoint(), input, DisplaySettings.defaults(metadata, input),
                ExportSelection.allChannels(metadata, 1, 1), rois.snapshot(), ReviewUiState.defaults(),
                Optional.empty(), controller.snapshotBoundaryWarpDraft());
    }

    private static boolean[] tissueMask() {
        final boolean[] pixels = new boolean[100 * 80];
        for (int y = 8; y <= 56; y++) {
            for (int x = 12; x <= 80; x++) pixels[y * 100 + x] = true;
        }
        return pixels;
    }
}
