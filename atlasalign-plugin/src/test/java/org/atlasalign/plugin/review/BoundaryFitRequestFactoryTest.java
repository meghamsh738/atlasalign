package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.ReviewEdit;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.manual.BoundaryFitDraft;
import org.atlasalign.application.manual.BoundaryExteriorArc;
import org.atlasalign.application.manual.BoundaryFitModel;
import org.atlasalign.application.manual.BoundaryFitSample;
import org.atlasalign.application.manual.BoundaryFitRequest;
import org.atlasalign.application.manual.BoundaryWarpRequest;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.application.manual.ManualWarpControl;
import org.atlasalign.application.manual.ManualWarpControlOrigin;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class BoundaryFitRequestFactoryTest {

    private static final double ATLAS_SCALE = 0.2;

    @Test
    void guidedFullDraftPlacesFourNumberedAnchorsPerAtlasSide() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());

        final BoundaryFitDraft draft = BoundaryFitRequestFactory
                .createGuidedDraft(session.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.LEFT);

        assertEquals(8, draft.anchors().size());
        assertEquals(8, draft.anchors().stream()
                .map(anchor -> anchor.id()).distinct().count());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8),
                draft.anchors().stream().map(anchor -> anchor.ordinal())
                        .toList());
        assertTrue(draft.anchors().stream().allMatch(anchor ->
                anchor.tissuePreviewPoint().isEmpty()));
        assertTrue(draft.anchors().stream().allMatch(anchor ->
                !anchor.positionLabel().isBlank()));
        assertTrue(draft.anchors().stream()
                .map(anchor -> anchor.positionLabel()).distinct().count()
                >= 4, "anchors should provide distributed directional hints");
        assertTrue(draft.anchors().subList(0, 4).stream().allMatch(anchor ->
                anchor.atlasPreviewPoint().x() < 228 * ATLAS_SCALE));
        assertTrue(draft.anchors().subList(4, 8).stream().allMatch(anchor ->
                anchor.atlasPreviewPoint().x() >= 228 * ATLAS_SCALE));
        assertEquals(draft, BoundaryFitRequestFactory.createGuidedDraft(
                session.state(), ReviewPluginFixtures.plane(240),
                BoundaryFitModel.SIMILARITY,
                ManualHemisphereWarp2D.AtlasSide.LEFT),
                "numbered atlas anchors must replay deterministically");
    }

    @Test
    void guidedHalfAndDisjoinedDraftsPlaceSixAnchorsOnTargetArc() {
        final AlignmentReviewSession half = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis(
                        SectionGeometry.IMAGE_LEFT_HALF));
        half.apply(new ReviewEdit.SetObservedHemisphere(
                ObservedAnatomicalHemisphere.LEFT));
        final BoundaryFitDraft halfDraft = BoundaryFitRequestFactory
                .createGuidedDraft(half.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.RIGHT);

        assertEquals(6, halfDraft.anchors().size());
        assertTrue(halfDraft.request().targetSide().isEmpty());
        assertTrue(halfDraft.anchors().stream().allMatch(anchor ->
                anchor.atlasPreviewPoint().x() < 228 * ATLAS_SCALE),
                "Half anchors must remain on the explicit visible exterior arc");
        assertTrue(halfDraft.request().tissueBoundary().stream()
                .mapToDouble(sample -> sample.point().x()).max()
                .orElseThrow() < 90,
                "the probable straight Half cut edge must be excluded");

        final AlignmentReviewSession disjoined = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        disjoined.apply(new ReviewEdit.SetReviewSectionMode(
                ReviewSectionMode.DISJOINED));
        final BoundaryFitDraft disjoinedDraft = BoundaryFitRequestFactory
                .createGuidedDraft(disjoined.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.RIGHT);

        assertEquals(6, disjoinedDraft.anchors().size());
        assertEquals(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                disjoinedDraft.request().targetSide().orElseThrow());
        assertTrue(disjoinedDraft.anchors().stream().allMatch(anchor ->
                anchor.atlasPreviewPoint().x() >= 228 * ATLAS_SCALE),
                "Disjoined anchors must remain on the active atlas half");
    }

    @Test
    void extractsOnlyTheExteriorAtlasBoundaryAndNotInternalHoles() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());

        final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                session.state(), planeWithInternalHole(),
                BoundaryFitModel.SIMILARITY,
                ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

        assertFalse(request.atlasBoundary().isEmpty());
        assertTrue(request.atlasBoundary().stream().allMatch(sample -> {
            final double rawX = sample.point().x() / ATLAS_SCALE;
            final double rawY = sample.point().y() / ATLAS_SCALE;
            return rawX <= 5.01 || rawX >= 53.99
                    || rawY <= 5.01 || rawY >= 33.99;
        }), "An internal annotation hole must not become a fitting target");
    }

    @Test
    void excludesABorderConnectedInterhemisphericCleft() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());

        final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                session.state(), planeWithBorderConnectedMidlineCleft(),
                BoundaryFitModel.SIMILARITY,
                ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

        assertTrue(request.atlasBoundary().stream().noneMatch(sample -> {
            final double rawX = sample.point().x() / ATLAS_SCALE;
            final double rawY = sample.point().y() / ATLAS_SCALE;
            return rawY > 5.01 && rawY <= 20.01
                    && (Math.abs(rawX - 28) < 0.01
                    || Math.abs(rawX - 31) < 0.01);
        }), "The border-connected atlas seam must not become a fitting target");
    }

    @Test
    void halfUsesOnlyTheExplicitlyVisibleAtlasSideButKeepsJoinedPlacement() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis(
                        SectionGeometry.IMAGE_LEFT_HALF));
        session.apply(new ReviewEdit.SetObservedHemisphere(
                ObservedAnatomicalHemisphere.LEFT));

        final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                session.state(), ReviewPluginFixtures.plane(240),
                BoundaryFitModel.SIMILARITY,
                ManualHemisphereWarp2D.AtlasSide.RIGHT, List.of());

        assertEquals(ReviewSectionMode.HALF, request.sectionMode());
        assertTrue(request.targetSide().isEmpty(),
                "Half fitting moves the complete joined atlas");
        assertTrue(request.atlasBoundary().stream().allMatch(sample ->
                sample.point().x() < 228 * ATLAS_SCALE));
    }

    @Test
    void halfWithUnsureLateralityUsesOnlyAConfidentImageSideSuggestion() {
        for (final AtlasOrientation orientation : List.of(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT)) {
            final AlignmentReviewSession session = new AlignmentReviewSession(
                    ReviewPluginFixtures.segmentedScaledAtlasBasis(
                            SectionGeometry.IMAGE_LEFT_HALF));
            if (session.state().content().reviewSectionMode()
                    != ReviewSectionMode.HALF) {
                session.apply(new ReviewEdit.SetReviewSectionMode(
                        ReviewSectionMode.HALF));
            }
            if (session.state().content().orientation() != orientation) {
                session.apply(new ReviewEdit.SetAtlasOrientation(orientation));
            }
            assertEquals(ObservedAnatomicalHemisphere.UNSURE,
                    session.state().content().observedHemisphere());

            final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                    session.state(), ReviewPluginFixtures.plane(240),
                    BoundaryFitModel.SIMILARITY,
                    ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

            assertEquals(ReviewSectionMode.HALF, request.sectionMode());
            assertTrue(request.targetSide().isEmpty());
            assertFalse(request.atlasBoundary().isEmpty());
            assertTrue(request.atlasBoundary().stream().allMatch(sample ->
                    sample.point().x() < 228 * ATLAS_SCALE),
                    "the suggested atlas side must still map onto the observed image-left half");
            assertTrue(request.tissueBoundary().stream()
                            .mapToDouble(sample -> sample.point().x()).max()
                            .orElseThrow() < 90,
                    "the image-left cut edge must be excluded regardless of reflection");
            assertEquals(ObservedAnatomicalHemisphere.UNSURE,
                    session.state().content().observedHemisphere(),
                    "a fit-side suggestion must not claim anatomical laterality");
        }

        for (final AtlasOrientation orientation : List.of(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT)) {
            final AlignmentReviewSession session = new AlignmentReviewSession(
                    ReviewPluginFixtures.segmentedScaledAtlasBasis(
                            SectionGeometry.IMAGE_RIGHT_HALF));
            if (session.state().content().reviewSectionMode()
                    != ReviewSectionMode.HALF) {
                session.apply(new ReviewEdit.SetReviewSectionMode(
                        ReviewSectionMode.HALF));
            }
            if (session.state().content().orientation() != orientation) {
                session.apply(new ReviewEdit.SetAtlasOrientation(orientation));
            }

            final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                    session.state(), ReviewPluginFixtures.plane(240),
                    BoundaryFitModel.SIMILARITY,
                    ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

            assertTrue(request.tissueBoundary().stream()
                            .mapToDouble(sample -> sample.point().x()).min()
                            .orElseThrow() > 15,
                    "the image-right cut edge must be excluded regardless of reflection");
        }
    }

    @Test
    void disjoinedRequestTargetsOnlyTheActiveHalf() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        session.apply(new ReviewEdit.SetReviewSectionMode(
                ReviewSectionMode.DISJOINED));

        final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                session.state(), ReviewPluginFixtures.plane(240),
                BoundaryFitModel.ORTHOGONAL_XY,
                ManualHemisphereWarp2D.AtlasSide.RIGHT, List.of());

        assertEquals(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                request.targetSide().orElseThrow());
        assertTrue(request.atlasBoundary().stream().allMatch(sample ->
                sample.point().x() >= 228 * ATLAS_SCALE));
    }

    @Test
    void reflectedRequestCanonicalizesAfterTheExplicitOrientation() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        session.apply(new ReviewEdit.SetAtlasOrientation(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT));

        final BoundaryFitRequest request = BoundaryFitRequestFactory.create(
                session.state(), ReviewPluginFixtures.plane(240),
                BoundaryFitModel.SIMILARITY,
                ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final var expected = session.state().basis().proposal().affine()
                .andThen(session.state().content()
                        .manualPreviewAdjustment())
                .andThen(session.state().content()
                        .postOutlinePreviewAdjustment());

        assertTrue(session.state().preOutlineAtlasToPreview()
                .determinant() < 0,
                "the rendered atlas must retain the explicit reflection");
        assertEquals(expected,
                request.currentOrientedAtlasToPreview());
        assertTrue(request.currentOrientedAtlasToPreview()
                .determinant() > 0,
                "the fit source must begin after the explicit reflection");
    }

    @Test
    void reflectedFullAnchorsKeepRawPaneCoordinatesAndMappedPreviewPoints() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        session.apply(new ReviewEdit.SetAtlasOrientation(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT));

        final BoundaryFitDraft draft = BoundaryFitRequestFactory
                .createGuidedDraft(session.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.LEFT);

        assertEquals(8, draft.anchors().size());
        assertTrue(draft.anchors().subList(0, 4).stream().allMatch(anchor ->
                anchor.atlasPlanePoint().x() < 228));
        assertTrue(draft.anchors().subList(4, 8).stream().allMatch(anchor ->
                anchor.atlasPlanePoint().x() >= 228));
        assertRawPanePointsMapToPreview(session, draft);
    }

    @Test
    void reflectedHalfAnchorsStayOnTheVisibleRawAtlasArc() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis(
                        SectionGeometry.IMAGE_LEFT_HALF));
        session.apply(new ReviewEdit.SetAtlasOrientation(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT));
        session.apply(new ReviewEdit.SetObservedHemisphere(
                ObservedAnatomicalHemisphere.RIGHT));

        final BoundaryFitDraft draft = BoundaryFitRequestFactory
                .createGuidedDraft(session.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.LEFT);

        assertEquals(6, draft.anchors().size());
        assertTrue(draft.anchors().stream().allMatch(anchor ->
                anchor.atlasPlanePoint().x() >= 228),
                "the raw right hemisphere must remain on the atlas pane's right side even though reflection maps it to image left");
        assertTrue(draft.anchors().stream().allMatch(anchor ->
                anchor.atlasPreviewPoint().x() < 228 * ATLAS_SCALE));
        assertRawPanePointsMapToPreview(session, draft);
    }

    @Test
    void reflectedDisjoinedAnchorsKeepRawCoordinatesForTheActiveHalf() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        session.apply(new ReviewEdit.SetAtlasOrientation(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT));
        session.apply(new ReviewEdit.SetReviewSectionMode(
                ReviewSectionMode.DISJOINED));

        final BoundaryFitDraft draft = BoundaryFitRequestFactory
                .createGuidedDraft(session.state(),
                        ReviewPluginFixtures.plane(240),
                        BoundaryFitModel.SIMILARITY,
                        ManualHemisphereWarp2D.AtlasSide.RIGHT);

        assertEquals(6, draft.anchors().size());
        assertEquals(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                draft.request().targetSide().orElseThrow());
        assertTrue(draft.anchors().stream().allMatch(anchor ->
                anchor.atlasPlanePoint().x() >= 228));
        assertRawPanePointsMapToPreview(session, draft);
    }

    @Test
    void manualBoundaryWarpUsesDisplayedSideAndStartsManualFirst() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());

        final BoundaryWarpRequest request = BoundaryFitRequestFactory
                .createBoundaryWarp(session.state(),
                        ReviewPluginFixtures.plane(240),
                        ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

        assertEquals(ManualHemisphereWarp2D.AtlasSide.LEFT,
                request.targetSide());
        assertTrue(request.atlasBoundary().stream().allMatch(sample ->
                sample.point().x() < 228 * ATLAS_SCALE));
        assertTrue(request.matches().isEmpty(),
                "Border starts manual-first; suggestions are optional");
        assertTrue(request.exteriorArcs().stream().allMatch(arc ->
                arc.id().startsWith("atlas-exterior-left-")));
        assertEquals(session.state().contentRevision(),
                request.contentRevision());
        assertEquals(session.state().content().hemisphereWarp(),
                request.priorWarp());
    }

    @Test
    void reflectedStrictArcsKeepTheirRawAnatomicalSide() {
        final var plane = planeWithInternalHole();
        final AlignmentReviewSession direct = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final AlignmentReviewSession reflected = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        reflected.apply(new ReviewEdit.SetAtlasOrientation(
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT));

        final BoundaryWarpRequest directRequest = BoundaryFitRequestFactory
                .createBoundaryWarp(direct.state(), plane,
                        ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final BoundaryWarpRequest reflectedRequest = BoundaryFitRequestFactory
                .createBoundaryWarp(reflected.state(), plane,
                        ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());

        assertEquals(directRequest.exteriorArcs().stream()
                        .map(BoundaryExteriorArc::closed).toList(),
                reflectedRequest.exteriorArcs().stream()
                        .map(BoundaryExteriorArc::closed).toList());
        assertTrue(reflectedRequest.exteriorArcs().stream().allMatch(arc ->
                arc.id().startsWith("atlas-exterior-left-")));
        assertTrue(reflectedRequest.atlasBoundary().stream().allMatch(sample ->
                sample.point().x() > 228 * ATLAS_SCALE),
                "Reflection moves raw anatomical left to the displayed right");
        reflectedRequest.atlasBoundary().forEach(sample -> {
            final Point2D raw = BoundaryFitRequestFactory.rawAtlasPlanePoint(
                    reflected.state(), Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT),
                    sample.point());
            assertTrue(raw.x() < (plane.width() - 1.0) * 0.5,
                    "Reflected preview coordinates must still invert to the selected raw left side");
        });
    }

    @Test
    void legacyFlatBoundaryConstructorMapsToOneArcWithoutChangingClosure() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final BoundaryWarpRequest template = BoundaryFitRequestFactory.createBoundaryWarp(
                session.state(), ReviewPluginFixtures.plane(240),
                ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final BoundaryFitSample first = new BoundaryFitSample(
                new Point2D(2, 2), new Point2D(-1, 0));
        final BoundaryFitSample second = new BoundaryFitSample(
                new Point2D(3, 2), new Point2D(0, -1));
        final BoundaryFitSample third = new BoundaryFitSample(
                new Point2D(3, 3), new Point2D(1, 0));
        final BoundaryWarpRequest legacyClosed = new BoundaryWarpRequest(
                template.contentRevision(), template.targetSide(), template.orientation(),
                template.sectionMode(), List.of(first, second, third, first),
                template.tissueBoundary(), List.of(), List.of(), List.of(), Optional.empty(),
                template.mappedAtlasMidline(), template.previewWidth(), template.previewHeight(),
                template.precondition(), template.sourceHash(), template.atlasHash());
        final BoundaryWarpRequest legacyOpen = new BoundaryWarpRequest(
                template.contentRevision(), template.targetSide(), template.orientation(),
                template.sectionMode(), List.of(first, second, third),
                template.tissueBoundary(), List.of(), List.of(), List.of(), Optional.empty(),
                template.mappedAtlasMidline(), template.previewWidth(), template.previewHeight(),
                template.precondition(), template.sourceHash(), template.atlasHash());

        assertEquals(1, legacyClosed.exteriorArcs().size());
        assertEquals("legacy-exterior", legacyClosed.exteriorArcs().get(0).id());
        assertTrue(legacyClosed.exteriorArcs().get(0).closed());
        assertEquals(List.of(first, second, third),
                legacyClosed.exteriorArcs().get(0).samples());
        assertEquals(1, legacyOpen.exteriorArcs().size());
        assertFalse(legacyOpen.exteriorArcs().get(0).closed());
        assertEquals(List.of(first, second, third),
                legacyOpen.exteriorArcs().get(0).samples());
    }

    @Test
    void strictBorderTraversesConcaveExteriorWithoutCentroidShortcuts() {
        final AlignmentReviewSession session =
                new AlignmentReviewSession(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final int width = 60;
        final int height = 40;
        final int[] annotation = new int[width * height];
        for (int y = 5; y <= 34; y++) {
            for (int x = 5; x <= 54; x++) {
                if (!(x <= 15 && y >= 15 && y <= 24)) {
                    annotation[y * width + x] = 1;
                }
            }
        }
        final var plane =
                new AtlasCoronalPlane(240, width, height, new int[annotation.length], annotation);
        final BoundaryWarpRequest request =
                BoundaryFitRequestFactory.createBoundaryWarp(
                        session.state(), plane, ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final var points = request.atlasBoundary().stream().map(sample -> sample.point()).toList();

        assertTrue(
                points.stream()
                        .anyMatch(
                                point ->
                                        Math.abs(point.x() / ATLAS_SCALE - 16) < 1e-8
                                                && point.y() / ATLAS_SCALE > 15
                                                && point.y() / ATLAS_SCALE < 24),
                "The concave bank is part of the actual exposed contour");
        for (final var arc : request.exteriorArcs()) {
            for (int index = 1; index < arc.samples().size(); index++) {
                assertTrue(
                        Math.hypot(
                                        arc.samples().get(index).point().x()
                                                - arc.samples().get(index - 1).point().x(),
                                        arc.samples().get(index).point().y()
                                                - arc.samples().get(index - 1).point().y())
                                <= Math.sqrt(2) * ATLAS_SCALE + 1e-8,
                        "Consecutive strict samples must follow neighboring contour pixels");
            }
            if (arc.closed()) {
                assertTrue(Math.hypot(
                                arc.samples().get(0).point().x()
                                        - arc.samples().get(arc.samples().size() - 1).point().x(),
                                arc.samples().get(0).point().y()
                                        - arc.samples().get(arc.samples().size() - 1).point().y())
                        <= Math.sqrt(2) * ATLAS_SCALE + 1e-8);
            }
        }
        assertTrue(request.exteriorArcs().stream().allMatch(arc -> !arc.closed()),
                "A half outline must stay open at the side split");
        assertEquals(points, request.exteriorArcs().stream()
                .flatMap(arc -> arc.samples().stream())
                .map(sample -> sample.point()).toList());
    }

    @Test
    void strictBorderKeepsVentralConcavityAndSeparatesExternalComponents() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final int width = 60;
        final int height = 40;
        final int[] annotation = new int[width * height];
        for (int y = 5; y <= 34; y++) {
            for (int x = 5; x <= 54; x++) {
                final boolean ventralNotch = x >= 26 && x <= 33 && y >= 20;
                final boolean internalHole = x >= 10 && x <= 12
                        && y >= 18 && y <= 20;
                if (!ventralNotch && !internalHole) {
                    annotation[y * width + x] = 1;
                }
            }
        }
        annotation[22 * width + 1] = 1;
        annotation[22 * width + 2] = 1;
        annotation[23 * width + 1] = 1;
        annotation[23 * width + 2] = 1;
        final var plane = new AtlasCoronalPlane(
                240, width, height, new int[annotation.length], annotation);

        final BoundaryWarpRequest request = BoundaryFitRequestFactory.createBoundaryWarp(
                session.state(), plane, ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final List<BoundaryExteriorArc> arcs = request.exteriorArcs();
        assertEquals(2, arcs.size(),
                "Keep the selected side's outline and the separate external island as distinct arcs");
        assertEquals(1, arcs.stream().filter(BoundaryExteriorArc::closed).count(),
                "A detached exterior component has its own closed arc");
        assertTrue(arcs.stream().flatMap(arc -> arc.samples().stream()).anyMatch(sample ->
                Math.abs(sample.point().x() / ATLAS_SCALE - 25) < 1e-8
                        && sample.point().y() / ATLAS_SCALE >= 20),
                "The lower midline concavity wall remains part of the true exterior");
        assertTrue(arcs.stream().flatMap(arc -> arc.samples().stream()).anyMatch(sample ->
                sample.point().x() / ATLAS_SCALE <= 2.01
                        && sample.point().y() / ATLAS_SCALE >= 21.99
                        && sample.point().y() / ATLAS_SCALE <= 23.01),
                "A disconnected component touching exterior background is covered");
        assertFalse(arcs.stream().flatMap(arc -> arc.samples().stream()).anyMatch(sample -> {
            final double x = sample.point().x() / ATLAS_SCALE;
            final double y = sample.point().y() / ATLAS_SCALE;
            return x >= 9 && x <= 13 && y >= 17 && y <= 21;
        }), "A true internal hole must not create an exterior arc");
        assertTrue(Math.hypot(
                        arcs.get(0).samples().get(arcs.get(0).samples().size() - 1)
                                .point().x() - arcs.get(1).samples().get(0).point().x(),
                        arcs.get(0).samples().get(arcs.get(0).samples().size() - 1)
                                .point().y() - arcs.get(1).samples().get(0).point().y())
                > Math.sqrt(2) * ATLAS_SCALE,
                "The flat compatibility view exposes no invented connection between arcs");
    }

    @Test
    void strictWholeUnionKeepsTrueCleftBanksWithoutClosingTheAnatomicalSideSplit() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final var plane = planeWithBorderConnectedMidlineCleft();
        final BoundaryWarpRequest left = BoundaryFitRequestFactory.createBoundaryWarp(
                session.state(), plane, ManualHemisphereWarp2D.AtlasSide.LEFT, List.of());
        final BoundaryWarpRequest right = BoundaryFitRequestFactory.createBoundaryWarp(
                session.state(), plane, ManualHemisphereWarp2D.AtlasSide.RIGHT, List.of());

        assertTrue(left.exteriorArcs().stream().flatMap(arc -> arc.samples().stream())
                .map(sample -> BoundaryFitRequestFactory.rawAtlasPlanePoint(
                        session.state(), Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT),
                        sample.point()))
                .anyMatch(point -> Math.abs(point.x() - 28) < 1e-8
                        && point.y() >= 5 && point.y() <= 20),
                "The selected left union bank of a real cleft remains exterior");
        assertTrue(right.exteriorArcs().stream().flatMap(arc -> arc.samples().stream())
                .map(sample -> BoundaryFitRequestFactory.rawAtlasPlanePoint(
                        session.state(), Optional.of(ManualHemisphereWarp2D.AtlasSide.RIGHT),
                        sample.point()))
                .anyMatch(point -> Math.abs(point.x() - 31) < 1e-8
                        && point.y() >= 5 && point.y() <= 20),
                "The selected right union bank of a real cleft remains exterior");

        assertOpenSideArcsDoNotCloseAtMidline(
                session, left, ManualHemisphereWarp2D.AtlasSide.LEFT);
        assertOpenSideArcsDoNotCloseAtMidline(
                session, right, ManualHemisphereWarp2D.AtlasSide.RIGHT);
    }

    @Test
    void strictTissueContourRetainsCutEdgeAndClosedTraversalForArcSelection() {
        final AlignmentReviewSession session =
                new AlignmentReviewSession(
                        ReviewPluginFixtures.segmentedScaledAtlasBasis(
                                SectionGeometry.IMAGE_LEFT_HALF));
        session.apply(new ReviewEdit.SetObservedHemisphere(ObservedAnatomicalHemisphere.LEFT));
        final var request =
                BoundaryFitRequestFactory.createBoundaryWarp(
                        session.state(),
                        ReviewPluginFixtures.plane(240),
                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                        List.of());
        assertEquals(
                request.tissueBoundary().get(0),
                request.tissueBoundary().get(request.tissueBoundary().size() - 1),
                "Keep actual polygon traversal; accepted source arcs determine which tissue edge is used");
    }

    @Test
    void strictContourIncludesInstalledMeshCrossingsBetweenAtlasPixels() {
        final var session =
                new AlignmentReviewSession(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final var side = ManualHemisphereWarp2D.AtlasSide.LEFT;
        final List<ManualWarpControl> controls =
                List.of(
                        new ManualWarpControl(
                                "a",
                                side,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "test",
                                new Point2D(2.13, 2.17),
                                new Point2D(2.23, 2.17)),
                        new ManualWarpControl(
                                "b",
                                side,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "test",
                                new Point2D(12.13, 2.17),
                                new Point2D(12.13, 2.17)),
                        new ManualWarpControl(
                                "c",
                                side,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "test",
                                new Point2D(2.13, 12.17),
                                new Point2D(2.13, 12.17)),
                        new ManualWarpControl(
                                "d",
                                side,
                                ManualWarpControlOrigin.USER_PLACED_INTERIOR,
                                "test",
                                new Point2D(12.13, 12.17),
                                new Point2D(12.13, 12.17)));
        final double middle = (session.state().basis().atlas().atlasPlaneWidth() - 1.0) * 0.5;
        final double lastY = session.state().basis().atlas().atlasPlaneHeight() - 1.0;
        final var prior =
                ManualHemisphereWarp2D.fit(
                        controls,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.FULL,
                        new ManualHemisphereWarp2D.MidlineSegment(
                                session.state()
                                        .mapAtlasBeforeHemisphereWarp(new Point2D(middle, 0)),
                                session.state()
                                        .mapAtlasBeforeHemisphereWarp(new Point2D(middle, lastY))),
                        100,
                        80);
        final var state =
                new AlignmentReviewState(
                        session.state().basis(),
                        session.state()
                                .content()
                                .withHemisphereWarpForProjection(Optional.of(prior)),
                        session.state().contentRevision());
        final var request =
                BoundaryFitRequestFactory.createBoundaryWarp(
                        state, planeWithInternalHole(), side, List.of());
        assertTrue(
                request.atlasBoundary().stream()
                        .anyMatch(
                                sample -> {
                                    final Point2D original = prior.inverse(side, sample.point());
                                    final double rawX = original.x() / ATLAS_SCALE;
                                    final double rawY = original.y() / ATLAS_SCALE;
                                    return Math.abs(rawX - Math.rint(rawX)) > 1e-6
                                            || Math.abs(rawY - Math.rint(rawY)) > 1e-6;
                                }),
                "The ordered path must include exact field kinks between integer atlas pixel centers");
    }

    @Test
    void halfBoundaryWarpRetainsEveryTissueSupportedAtlasSide() {
        final AlignmentReviewSession session = new AlignmentReviewSession(
                ReviewPluginFixtures.segmentedScaledAtlasBasis(
                        SectionGeometry.IMAGE_LEFT_HALF));
        session.apply(new ReviewEdit.SetObservedHemisphere(
                ObservedAnatomicalHemisphere.LEFT));

        final BoundaryWarpRequest oppositeRemnant = BoundaryFitRequestFactory
                .createBoundaryWarp(session.state(),
                        ReviewPluginFixtures.plane(240),
                        ManualHemisphereWarp2D.AtlasSide.RIGHT, List.of());
        final BoundaryWarpRequest request = BoundaryFitRequestFactory
                .createBoundaryWarp(session.state(),
                        ReviewPluginFixtures.plane(240),
                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                        List.of());

        assertEquals(ReviewSectionMode.HALF, request.sectionMode());
        assertEquals(ManualHemisphereWarp2D.AtlasSide.LEFT,
                request.targetSide());
        assertEquals(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                oppositeRemnant.targetSide(),
                "Half keeps the complete atlas so a supported contralateral remnant can be refined");
        assertTrue(request.exteriorArcs().stream().allMatch(arc ->
                arc.id().startsWith("atlas-exterior-left-")));
        assertTrue(oppositeRemnant.exteriorArcs().stream().allMatch(arc ->
                arc.id().startsWith("atlas-exterior-right-")));
    }

    private static void assertRawPanePointsMapToPreview(
            final AlignmentReviewSession session,
            final BoundaryFitDraft draft) {
        draft.anchors().forEach(anchor -> {
            final var mapped = BoundaryFitRequestFactory
                    .mappedAtlasPreviewPoint(session.state(),
                            draft.request().targetSide(),
                            anchor.atlasPlanePoint());
            assertEquals(mapped.x(), anchor.atlasPreviewPoint().x(), 1e-9,
                    "raw atlas-pane X must map to the displayed preview X");
            assertEquals(mapped.y(), anchor.atlasPreviewPoint().y(), 1e-9,
                    "raw atlas-pane Y must map to the displayed preview Y");
        });
    }

    private static void assertOpenSideArcsDoNotCloseAtMidline(
            final AlignmentReviewSession session,
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D.AtlasSide side) {
        for (final BoundaryExteriorArc arc : request.exteriorArcs()) {
            assertFalse(arc.closed(),
                    "A selected anatomical side is open at the union boundary split");
            final List<Point2D> raw = arc.samples().stream()
                    .map(sample -> BoundaryFitRequestFactory.rawAtlasPlanePoint(
                            session.state(), Optional.of(side), sample.point()))
                    .toList();
            assertTrue(raw.stream().noneMatch(point ->
                    Math.abs(point.x() - 29.5) < 1e-8),
                    "The tracer must not synthesize a straight midline closing edge");
            for (int index = 1; index < raw.size(); index++) {
                assertTrue(Math.hypot(raw.get(index).x() - raw.get(index - 1).x(),
                                raw.get(index).y() - raw.get(index - 1).y())
                                <= Math.sqrt(2) + 1e-8,
                        "Each arc must follow neighboring exposed contour pixels");
            }
        }
    }

    private static AtlasCoronalPlane planeWithInternalHole() {
        final int width = 60;
        final int height = 40;
        final int[] template = new int[width * height];
        final int[] annotation = new int[width * height];
        for (int y = 5; y <= 34; y++) {
            for (int x = 5; x <= 54; x++) {
                final boolean hole = x >= 20 && x <= 39
                        && y >= 15 && y <= 24;
                if (!hole) {
                    template[y * width + x] = 1_000;
                    annotation[y * width + x] = 1;
                }
            }
        }
        return new AtlasCoronalPlane(
                240, width, height, template, annotation);
    }

    private static AtlasCoronalPlane planeWithBorderConnectedMidlineCleft() {
        final int width = 60;
        final int height = 40;
        final int[] template = new int[width * height];
        final int[] annotation = new int[width * height];
        for (int y = 5; y <= 34; y++) {
            for (int x = 5; x <= 54; x++) {
                final boolean cleft = x >= 29 && x <= 30 && y <= 20;
                if (!cleft) {
                    template[y * width + x] = 1_000;
                    annotation[y * width + x] = 1;
                }
            }
        }
        return new AtlasCoronalPlane(
                240, width, height, template, annotation);
    }
}
