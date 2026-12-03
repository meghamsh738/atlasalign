package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class BoundaryWarpSolverTest {

    private static final int WIDTH = 400;
    private static final int HEIGHT = 300;
    private static final String HASH = "a".repeat(64);
    private static final ManualHemisphereWarp2D.MidlineSegment MIDLINE =
            new ManualHemisphereWarp2D.MidlineSegment(
                    new Point2D(199.5, 0), new Point2D(199.5, 299));

    @Test
    void freshAutomaticHalfReleasesMissingRimAndPreservesNeighboringGap() {
        final var atlas = java.util.stream.IntStream.range(0, 8)
                .mapToObj(index -> new Point2D(80, 310 - 30 * index)).toList();
        final var tissue = java.util.stream.IntStream.range(0, 8)
                .mapToObj(index -> new Point2D(85, 280 - 30 * index)).toList();
        final var automatic = java.util.stream.IntStream.range(0, atlas.size())
                .mapToObj(index -> new BoundaryFitMatch("auto-" + index, atlas.get(index),
                        index == 1 ? new Point2D(85, 180) : new Point2D(85, atlas.get(index).y() - 5),
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true)).toList();
        final var original = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                atlas, tissue, automatic, List.of(), Optional.empty());
        final var supported = AutomaticHalfBorderProposal.restrictToObservedRim(original);

        assertEquals(List.of("auto-0", "auto-1"), supported.matches().stream()
                .filter(match -> !match.included()).map(BoundaryFitMatch::id).toList());
        assertEquals(original.baselinePoints(), supported.baselinePoints());
        assertEquals(original.matches().subList(2, 8), supported.matches().subList(2, 8));
        final var coverage = AutomaticHalfBorderProposal.coverage(supported);
        assertEquals(6, coverage.included());
        assertEquals(2, coverage.excluded());
        assertEquals(5.0 / 7.0, coverage.fraction(), 1e-12);

        final var authored = new ArrayList<>(automatic);
        authored.set(1, new BoundaryFitMatch("auto-1", atlas.get(1), new Point2D(85, 180),
                BoundaryFitMatchOrigin.USER_PLACED, true));
        final var manual = original.withMatches(authored);
        assertEquals(manual, AutomaticHalfBorderProposal.restrictToObservedRim(manual));
        final var full = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.FULL,
                atlas, tissue, automatic, List.of(), Optional.empty());
        assertEquals(full, AutomaticHalfBorderProposal.restrictToObservedRim(full));
        final var unsupported = original.withMatches(automatic.stream().map(match ->
                match.withTissuePoint(new Point2D(170, match.tissuePreviewPoint().y()))).toList());
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> AutomaticHalfBorderProposal.restrictToObservedRim(unsupported))
                .getMessage().contains("Too little observed rim"));
    }

    @Test
    void measuredHalfFoldReleasesOnlyTheNearestIncludedAutoTarget() {
        final List<Point2D> atlas = atlasPoints();
        final List<Point2D> tissue = tissuePoints();
        final List<BoundaryFitMatch> automatic = java.util.stream.IntStream
                .range(0, atlas.size())
                .mapToObj(index -> new BoundaryFitMatch("auto-" + index,
                        atlas.get(index), tissue.get(index),
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true))
                .toList();
        final BoundaryWarpRequest request = requestFor(
                ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.HALF, atlas, tissue, automatic,
                List.of(), Optional.empty());
        final ManualWarpSafetyReport fold = ManualWarpSafetyReport.measured(
                ManualWarpSafetyGate.DETERMINANT, -0.01, 1e-13,
                ManualHemisphereWarp2D.AtlasSide.LEFT, atlas.get(3), "fold");

        assertTrue(AutomaticHalfBorderProposal.isFreshAutomaticHalfRequest(request));
        final var release = AutomaticHalfBorderProposal
                .releaseNearestTargetAtFold(request, fold).orElseThrow();

        assertEquals("auto-3", release.matchId());
        assertEquals(0, release.distancePixels(), 0);
        assertEquals(request.baselinePoints(), release.request().baselinePoints());
        assertEquals(request.matches().stream()
                .filter(match -> !match.id().equals(release.matchId())).toList(),
                release.request().matches().stream()
                        .filter(match -> !match.id().equals(release.matchId())).toList());
        assertTrue(request.matches().get(3).included(), "the original request remains unchanged");
        assertFalse(release.request().matches().get(3).included());
        assertEquals(BoundaryFitMatchOrigin.AUTO_SUGGESTED,
                release.request().matches().get(3).origin());
        assertEquals(atlas.size() - 1, release.request().matches().stream()
                .filter(BoundaryFitMatch::included).count());

        assertTrue(AutomaticHalfBorderProposal.releaseNearestTargetAtFold(
                request, ManualWarpSafetyReport.measured(
                        ManualWarpSafetyGate.ANISOTROPY, 3, 2,
                        ManualHemisphereWarp2D.AtlasSide.LEFT, atlas.get(3), "stretch"))
                .isEmpty(), "non-determinant safety failures cannot release a target");
        assertTrue(AutomaticHalfBorderProposal.releaseNearestTargetAtFold(
                request, ManualWarpSafetyReport.unmeasured(
                        ManualWarpSafetyGate.DETERMINANT,
                        ManualHemisphereWarp2D.AtlasSide.LEFT, null, "fold"))
                .isEmpty(), "an unlocated failure cannot select an automatic target");
        assertTrue(AutomaticHalfBorderProposal.releaseNearestTargetAtFold(
                request, ManualWarpSafetyReport.measured(
                        ManualWarpSafetyGate.DETERMINANT, -0.01, 1e-13,
                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                        new Point2D(100_000, 100_000), "remote fold"))
                .isEmpty(), "a fold remote from every generated target cannot release an unrelated dot");
        assertFalse(AutomaticHalfBorderProposal.isFreshAutomaticHalfRequest(
                request.withMatches(automatic.stream().map(match ->
                        match.id().equals("auto-3")
                                ? new BoundaryFitMatch(match.id(), match.atlasPreviewPoint(),
                                        match.tissuePreviewPoint(), BoundaryFitMatchOrigin.USER_PLACED, true)
                                : match).toList())));
    }

    @Test
    void automaticHalfSkipsAFrameCutButKeepsAnIsolatedTouchAndManualTargets() {
        final var tissue = List.of(new Point2D(45, 0), new Point2D(55, 0), new Point2D(70, 40),
                new Point2D(95, 0), new Point2D(110, 36), new Point2D(130, 45), new Point2D(145, 55),
                new Point2D(155, 70), new Point2D(40, 80), new Point2D(35, 0));
        final var atlas = List.of(new Point2D(45, 2), new Point2D(53, 2), new Point2D(70, 40),
                new Point2D(95, 2), new Point2D(110, 36), new Point2D(130, 45), new Point2D(145, 55),
                new Point2D(155, 70));
        final var automatic = java.util.stream.IntStream.range(0, atlas.size())
                .mapToObj(i -> new BoundaryFitMatch("frame-" + i, atlas.get(i),
                        i == 1 ? new Point2D(53, 0) : tissue.get(i),
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true)).toList();
        final var request = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                atlas, tissue, automatic, List.of(), Optional.empty());
        final var restricted = AutomaticHalfBorderProposal.restrictToObservedRim(request);
        assertEquals(List.of("frame-0", "frame-1"), restricted.matches().stream()
                .filter(match -> !match.included()).map(BoundaryFitMatch::id).toList());
        assertTrue(AutomaticHalfBorderProposal.reviewHint(restricted).contains("2 excluded dots are at the image boundary"));
        final var authored = new ArrayList<>(automatic);
        authored.set(0, new BoundaryFitMatch("frame-0", atlas.get(0), tissue.get(0),
                BoundaryFitMatchOrigin.USER_PLACED, true));
        assertEquals(authored, AutomaticHalfBorderProposal.restrictToObservedRim(request.withMatches(authored)).matches());
    }

    @Test
    void manualPairsMapExactlyWhileInfluenceStaysLocalAndOppositeSideIsIdentity() {
        final List<BoundaryFitMatch> matches = manualMatches();

        final BoundaryWarpCandidate candidate = new BoundaryWarpSolver()
                .solve(request(matches, List.of(), Optional.empty()));

        assertEquals(matches.size(), candidate.includedMatchCount());
        for (final ManualWarpControl control
                : candidate.replacementControls()) {
            assertPoint(control.targetPoint(), candidate.validatedWarp()
                    .apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                            control.sourcePoint()), 1e-9);
            assertEquals(ManualWarpControlOrigin
                    .ATLAS_TISSUE_BOUNDARY_PAIR, control.origin());
            assertEquals(BoundaryWarpSolver.GROUP_ID, control.groupId());
        }
        final Point2D deepInterior = new Point2D(155, 150);
        assertPoint(deepInterior, candidate.validatedWarp().apply(
                ManualHemisphereWarp2D.AtlasSide.LEFT, deepInterior), 1e-9);
        final Point2D oppositeSide = new Point2D(310, 150);
        assertPoint(oppositeSide, candidate.validatedWarp().apply(
                ManualHemisphereWarp2D.AtlasSide.RIGHT, oppositeSide), 1e-9);
        assertNotEquals(candidate.replacementControls().get(2).sourcePoint(),
                candidate.replacementControls().get(2).targetPoint());
    }

    @Test
    void replacingBorderGroupRetainsExistingInteriorControlsExactly() {
        final List<ManualWarpControl> interior = identityInteriorControls();
        final ManualHemisphereWarp2D prior = ManualHemisphereWarp2D.fit(
                interior,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL, MIDLINE, WIDTH, HEIGHT);

        final BoundaryWarpCandidate candidate = new BoundaryWarpSolver()
                .solve(request(manualMatches(), interior,
                        Optional.of(prior)));

        assertEquals(interior.size() + manualMatches().size(),
                candidate.validatedWarp().controls().size());
        assertTrue(candidate.validatedWarp().controls()
                .containsAll(interior));
        for (final ManualWarpControl control : interior) {
            assertPoint(control.targetPoint(), candidate.validatedWarp()
                    .apply(control.atlasSide(), control.sourcePoint()), 1e-9);
        }

        final List<BoundaryFitMatch> replacementMatches = manualMatches()
                .stream().map(match -> match.withTissuePoint(new Point2D(
                        match.tissuePreviewPoint().x() - 1,
                        match.tissuePreviewPoint().y())))
                .toList();
        final BoundaryWarpRequest next = request(replacementMatches,
                candidate.validatedWarp().controls(),
                Optional.of(candidate.validatedWarp()));
        final BoundaryWarpCandidate replacement = new BoundaryWarpSolver()
                .solve(next);

        assertEquals(interior.size() + replacementMatches.size(),
                replacement.validatedWarp().controls().size(),
                "Set Border must replace, not append, its group");
        assertEquals(replacementMatches.size(), replacement.validatedWarp()
                .controls().stream().filter(control -> control.groupId()
                        .equals(BoundaryWarpSolver.GROUP_ID)).count());
    }

    @Test
    void suggestionAndSolveAreDeterministic() {
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        final BoundaryWarpRequest empty = request(
                List.of(), List.of(), Optional.empty());

        final BoundaryWarpRequest firstSuggestion = solver.suggest(empty);
        final BoundaryWarpRequest secondSuggestion = solver.suggest(empty);
        final BoundaryWarpCandidate first = solver.solve(firstSuggestion);
        final BoundaryWarpCandidate second = solver.solve(secondSuggestion);

        assertEquals(firstSuggestion.matches(), secondSuggestion.matches());
        assertTrue(first.includedMatchCount() >= 4);
        assertTrue(first.includedMatchCount() <= 24);
        assertEquals(first.inputHash(), second.inputHash());
        assertEquals(first.validatedWarp().diagnostics().contentSha256(),
                second.validatedWarp().diagnostics().contentSha256());
    }

    @Test
    void requestHashBindsTheTissueOutlineAndEverySupportPolicy() {
        final var original = request(manualMatches(), List.of(), Optional.empty());
        final var solver = new BoundaryWarpSolver();
        final String originalHash = solver.preview(original).inputHash();
        final String changedHash = "b".repeat(64);
        final List<ManualWarpPrecondition> changedInputs = List.of(
                new ManualWarpPrecondition(HASH, HASH, Optional.of(changedHash),
                        false, Optional.empty(), Optional.empty()),
                new ManualWarpPrecondition(HASH, HASH, Optional.empty(),
                        true, Optional.empty(), Optional.empty()),
                new ManualWarpPrecondition(HASH, HASH, Optional.empty(), false,
                        org.atlasalign.application.HalfAtlasCoverage.INCLUDE_OPPOSITE_REMNANT,
                        Optional.empty(), Optional.empty()),
                new ManualWarpPrecondition(HASH, HASH, Optional.empty(),
                        false, Optional.of(changedHash), Optional.empty()));
        for (final var changed : changedInputs) {
            assertNotEquals(originalHash, solver.preview(copyOutlineInputs(
                    original, original.tissueBoundary(), changed)).inputHash());
        }
        final var changedOutline = new ArrayList<>(original.tissueBoundary());
        final var first = changedOutline.get(0);
        changedOutline.set(0, new BoundaryFitSample(
                new Point2D(first.point().x() + 0.25, first.point().y()), first.normal()));
        assertNotEquals(originalHash, solver.preview(copyOutlineInputs(
                original, changedOutline, original.precondition())).inputHash(),
                "An outline edit must change the hash even when selected endpoints stay fixed");
        changedOutline.set(0, new BoundaryFitSample(first.point(),
                new Point2D(-first.normal().y(), first.normal().x())));
        assertNotEquals(originalHash, solver.preview(copyOutlineInputs(
                original, changedOutline, original.precondition())).inputHash());
    }

    private static BoundaryWarpRequest copyOutlineInputs(
            final BoundaryWarpRequest request,
            final List<BoundaryFitSample> tissue,
            final ManualWarpPrecondition precondition) {
        return new BoundaryWarpRequest(request.contentRevision(), request.targetSide(),
                request.orientation(), request.sectionMode(), request.atlasBoundary(), tissue,
                request.matches(), request.baselinePoints(), request.priorControls(),
                request.priorWarp(), request.mappedAtlasMidline(), request.previewWidth(),
                request.previewHeight(), precondition, request.sourceHash(), request.atlasHash(),
                request.exteriorArcs(), request.matchArcIds());
    }

    @Test
    void supportsEveryDenseBoundaryChoiceAndKeepsAmbiguousPointsVisible() {
        final List<Point2D> atlas = ellipsePoints(
                new Point2D(105, 150), 78, 122, 96);
        final List<Point2D> nearTissue = shifted(atlas, -1, 1);
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        for (final int density : List.of(4, 6, 8, 12, 16, 24, 36, 48)) {
            final BoundaryWarpRequest suggested = solver.suggest(requestFor(
                    ManualHemisphereWarp2D.AtlasSide.LEFT,
                    AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                    ReviewSectionMode.FULL, atlas, nearTissue, List.of(),
                    List.of(), Optional.empty()), density);
            assertEquals(density, suggested.matches().size(),
                    "density=" + density);
            assertEquals(density, suggested.matches().stream()
                    .map(BoundaryFitMatch::tissuePreviewPoint)
                    .distinct().count(),
                    "dense monotonic suggestions must not reuse a tissue endpoint at density="
                            + density);
        }

        final List<Point2D> farTissue = shifted(atlas, 190, 0);
        final BoundaryWarpRequest ambiguous = solver.suggest(requestFor(
                ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL, atlas, farTissue, List.of(),
                List.of(), Optional.empty()), 24);
        assertEquals(24, ambiguous.matches().size());
        assertTrue(ambiguous.matches().stream()
                .allMatch(BoundaryFitMatch::included),
                "automatic proposals must never silently exclude difficult endpoints");
    }

    @Test
    void firstFinitePairProducesAnUnappliedExactEndpointPreview() {
        final BoundaryFitMatch only = match("one",
                new Point2D(100, 80), new Point2D(102, 79));
        final BoundaryWarpPreview preview = new BoundaryWarpSolver().preview(
                request(List.of(only), List.of(), Optional.empty()));

        assertPoint(only.tissuePreviewPoint(), preview.field().apply(
                ManualHemisphereWarp2D.AtlasSide.LEFT,
                only.atlasPreviewPoint()), 1e-9);
        final Point2D nearby = new Point2D(
                only.atlasPreviewPoint().x() + 8,
                only.atlasPreviewPoint().y());
        final Point2D mappedNearby = preview.field().apply(
                ManualHemisphereWarp2D.AtlasSide.LEFT, nearby);
        final double endpointDisplacement = Math.hypot(
                only.tissuePreviewPoint().x()
                        - only.atlasPreviewPoint().x(),
                only.tissuePreviewPoint().y()
                        - only.atlasPreviewPoint().y());
        final double nearbyDisplacement = Math.hypot(
                mappedNearby.x() - nearby.x(),
                mappedNearby.y() - nearby.y());
        assertTrue(nearbyDisplacement > 0
                && nearbyDisplacement < endpointDisplacement,
                "a one-pair ghost must taper inside its compact support");
        final Point2D opposite = new Point2D(170, 120);
        assertPoint(opposite, preview.field().apply(
                ManualHemisphereWarp2D.AtlasSide.RIGHT, opposite), 0);
        assertEquals(1, preview.request().matches().size());
    }

    @Test
    void reflectedAndDisjoinedRequestsKeepAnatomicalSidesIndependent() {
        final List<Point2D> reflectedAtlas = mirrored(atlasPoints());
        final List<Point2D> reflectedTissue = mirrored(tissuePoints());
        final BoundaryWarpCandidate reflected = new BoundaryWarpSolver()
                .solve(requestFor(
                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT,
                        ReviewSectionMode.FULL,
                        reflectedAtlas, reflectedTissue,
                        matches(reflectedAtlas, reflectedTissue),
                        List.of(), Optional.empty()));

        for (final ManualWarpControl control
                : reflected.replacementControls()) {
            assertEquals(ManualHemisphereWarp2D.AtlasSide.LEFT,
                    control.atlasSide());
            assertPoint(control.targetPoint(), reflected.validatedWarp()
                    .apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                            control.sourcePoint()), 1e-9);
        }
        final Point2D reflectedOpposite = new Point2D(80, 150);
        assertPoint(reflectedOpposite, reflected.validatedWarp().apply(
                ManualHemisphereWarp2D.AtlasSide.RIGHT,
                reflectedOpposite), 1e-9);

        final List<Point2D> disjoinedTissue = shifted(
                reflectedAtlas, 1.0, 0.0);
        final BoundaryWarpCandidate disjoined = new BoundaryWarpSolver()
                .solve(requestFor(
                        ManualHemisphereWarp2D.AtlasSide.RIGHT,
                        AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                        ReviewSectionMode.DISJOINED,
                        reflectedAtlas, disjoinedTissue,
                        matches(reflectedAtlas, disjoinedTissue),
                        List.of(), Optional.empty()));

        for (final ManualWarpControl control
                : disjoined.replacementControls()) {
            assertEquals(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                    control.atlasSide());
            assertPoint(control.targetPoint(), disjoined.validatedWarp()
                    .apply(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                            control.sourcePoint()), 1e-9);
        }
        final Point2D disjoinedOpposite = new Point2D(90, 150);
        assertPoint(disjoinedOpposite, disjoined.validatedWarp().apply(
                ManualHemisphereWarp2D.AtlasSide.LEFT,
                disjoinedOpposite), 1e-9);
    }

    @Test
    void rejectsClusteredPairsAndExcessiveMovement() {
        final List<BoundaryFitMatch> clustered = List.of(
                match("cluster-1", new Point2D(90, 28),
                        new Point2D(90, 24)),
                match("cluster-2", new Point2D(95, 29),
                        new Point2D(95, 25)),
                match("cluster-3", new Point2D(100, 30),
                        new Point2D(100, 26)),
                match("cluster-4", new Point2D(105, 31),
                        new Point2D(105, 27)));
        final ManualWarpException coverage = assertThrows(
                ManualWarpException.class,
                () -> new BoundaryWarpSolver().solve(request(
                        clustered, List.of(), Optional.empty())));
        assertEquals(ManualWarpFailureKind.INVALID_CONTROL,
                coverage.kind());

        final List<BoundaryFitMatch> unsafe = new ArrayList<>(
                manualMatches());
        final BoundaryFitMatch first = unsafe.get(3);
        unsafe.set(3, first.withTissuePoint(new Point2D(195, 150)));
        final ManualWarpException displacement = assertThrows(
                ManualWarpException.class,
                () -> new BoundaryWarpSolver().solve(request(
                        unsafe, List.of(), Optional.empty())));
        assertEquals(ManualWarpFailureKind.EXCESSIVE_DISPLACEMENT,
                displacement.kind());
    }

    @Test
    void retainsLargeRequestedEndpointsAndFindsDeterministicSafeStep() {
        final List<BoundaryFitMatch> unsafe = new ArrayList<>(
                manualMatches());
        unsafe.set(3, unsafe.get(3).withTissuePoint(
                new Point2D(195, 150)));
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();

        final BoundaryWarpCandidate first = solver.solveSafestStep(
                request(unsafe, List.of(), Optional.empty()));
        final BoundaryWarpCandidate second = solver.solveSafestStep(
                request(unsafe, List.of(), Optional.empty()));

        assertTrue(first.safeStepFraction() < 1);
        assertTrue(first.safeStepFraction()
                >= BoundaryWarpSolver.MINIMUM_SAFE_STEP_FRACTION);
        assertEquals(unsafe, first.matches(),
                "the reviewer-requested dots remain editable");
        assertNotEquals(unsafe, first.auditedMatches(),
                "the installed step records its separately audited endpoints");
        assertEquals(first.safeStepFraction(), second.safeStepFraction());
        assertEquals(first.inputHash(), second.inputHash());
        assertTrue(first.limitingSafetyReport().isPresent());
        assertNotEquals(ManualWarpSafetyGate.UNKNOWN,
                first.limitingSafetyReport().orElseThrow().gate(),
                "a partial step must name the gate that limited the full request");
        for (final ManualWarpControl control : first.replacementControls()) {
            assertPoint(control.targetPoint(), first.validatedWarp().apply(
                    control.atlasSide(), control.sourcePoint()), 1e-9);
        }
    }

    @Test
    void repeatedSafeStepsRebaseOnTheExactlyInstalledBoundary() {
        final List<BoundaryFitMatch> requested = new ArrayList<>(
                manualMatches());
        requested.set(3, requested.get(3).withTissuePoint(
                new Point2D(195, 150)));
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        final BoundaryWarpCandidate first = solver.solveSafestStep(
                request(requested, List.of(), Optional.empty()));
        final BoundaryWarpRequest unchangedRemainder = request(requested,
                first.validatedWarp().controls(),
                Optional.of(first.validatedWarp()));
        final ManualWarpException noFurtherFraction = assertThrows(
                ManualWarpException.class,
                () -> solver.solveSafestStep(unchangedRemainder));
        assertEquals(ManualWarpSafetyGate.DISPLACEMENT,
                noFurtherFraction.safetyReport().orElseThrow().gate(),
                "a cumulative displacement limit cannot be bypassed by repeated clicks");

        final List<BoundaryFitMatch> nextRequested = new ArrayList<>(
                first.auditedMatches());
        nextRequested.set(2, nextRequested.get(2).withTissuePoint(
                new Point2D(nextRequested.get(2).tissuePreviewPoint().x() - 1,
                        nextRequested.get(2).tissuePreviewPoint().y())));
        final BoundaryWarpRequest rebased = request(nextRequested,
                first.validatedWarp().controls(),
                Optional.of(first.validatedWarp()));

        final BoundaryWarpCandidate second = solver.solveSafestStep(rebased);
        final BoundaryWarpCandidate replay = solver.solveSafestStep(rebased);

        assertEquals(second.safeStepFraction(), replay.safeStepFraction());
        assertEquals(second.inputHash(), replay.inputHash());
        assertEquals(second.auditedMatches(), replay.auditedMatches());
        for (final BoundaryWarpBaselinePoint baseline
                : rebased.baselinePoints()) {
            final ManualWarpControl installed = first.replacementControls()
                    .stream().filter(control -> control.id().equals(
                            baseline.controlId())).findFirst().orElseThrow();
            assertPoint(installed.sourcePoint(), baseline.sourcePoint(), 0);
            assertPoint(installed.targetPoint(), baseline.targetPoint(), 0);
            final BoundaryFitMatch wanted = nextRequested.stream()
                    .filter(match -> match.id().equals(baseline.matchId()))
                    .findFirst().orElseThrow();
            final BoundaryFitMatch audited = second.auditedMatches().stream()
                    .filter(match -> match.id().equals(baseline.matchId()))
                    .findFirst().orElseThrow();
            assertPoint(new Point2D(
                    baseline.targetPoint().x()
                            + second.safeStepFraction()
                            * (wanted.tissuePreviewPoint().x()
                            - baseline.targetPoint().x()),
                    baseline.targetPoint().y()
                            + second.safeStepFraction()
                            * (wanted.tissuePreviewPoint().y()
                            - baseline.targetPoint().y())),
                    audited.tissuePreviewPoint(), 1e-12);
        }
    }

    @Test
    void exclusionsRetainInstalledBorderEverywhereWhenNoMovementIsRequested() {
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        final BoundaryWarpCandidate installed = solver.solve(
                request(manualMatches(), List.of(), Optional.empty()));
        final BoundaryWarpRequest baseline = request(installed.auditedMatches(),
                installed.validatedWarp().controls(), Optional.of(installed.validatedWarp()));
        final List<BoundaryFitMatch> excluded = new ArrayList<>(baseline.matches());
        excluded.set(5, excluded.get(5).withIncluded(false));
        excluded.set(6, excluded.get(6).withIncluded(false));
        final BoundaryWarpCandidate candidate = solver.solveSafestStep(baseline.withMatches(excluded));
        assertEquals(5, candidate.includedMatchCount());
        assertEquals(7, candidate.replacementControls().size());
        for (int y = 0; y < HEIGHT; y += 7) {
            for (int x = 0; x < WIDTH; x += 7) {
                final Point2D point = new Point2D(x, y);
                assertPoint(installed.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT, point),
                        candidate.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT, point), 1e-9);
            }
        }
        final List<BoundaryFitMatch> moved = new ArrayList<>(excluded);
        moved.set(2, moved.get(2).withTissuePoint(new Point2D(25.5, 90)));
        final BoundaryWarpCandidate changed = solver.solveSafestStep(baseline.withMatches(moved));
        assertTrue(changed.validatedWarp().controls().containsAll(
                installed.replacementControls().subList(5, 7)));
        for (final ManualWarpControl control : installed.replacementControls().subList(5, 7)) {
            assertPoint(changed.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                            control.sourcePoint()),
                    changed.previewDeltaWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                            control.targetPoint()), 1e-9);
        }
        assertNotEquals(candidate.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                baseline.baselineFor(moved.get(2).id()).sourcePoint()),
                changed.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                        baseline.baselineFor(moved.get(2).id()).sourcePoint()));
    }

    @Test
    void previewCorrespondenceEqualsAppliedFieldBetweenControlsAfterPartialWarp() {
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        final List<BoundaryFitMatch> requested = new ArrayList<>(manualMatches());
        requested.set(3, requested.get(3).withTissuePoint(new Point2D(195, 150)));
        final BoundaryWarpCandidate first = solver.solveSafestStep(
                request(requested, List.of(), Optional.empty()));
        final BoundaryWarpRequest baseline = request(first.auditedMatches(),
                first.validatedWarp().controls(), Optional.of(first.validatedWarp()));
        final List<BoundaryFitMatch> revised = new ArrayList<>(baseline.matches());
        revised.set(2, revised.get(2).withTissuePoint(new Point2D(25.5, 90)));
        revised.set(5, revised.get(5).withIncluded(false));
        final BoundaryWarpCandidate next = solver.solveSafestStep(baseline.withMatches(revised));
        for (int y = 5; y < HEIGHT; y += 11) {
            for (int x = 5; x < 195; x += 11) {
                final Point2D source = new Point2D(x, y);
                final Point2D installed = first.validatedWarp().apply(
                        ManualHemisphereWarp2D.AtlasSide.LEFT, source);
                assertPoint(next.validatedWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT, source),
                        next.previewDeltaWarp().apply(ManualHemisphereWarp2D.AtlasSide.LEFT, installed), 1e-8);
            }
        }
    }

    @Test
    void invalidBaselineRetainsTheUnderlyingDiagnosticCause() {
        final List<BoundaryFitMatch> duplicated = new ArrayList<>(manualMatches());
        duplicated.set(1, duplicated.get(1).withAtlasPoint(
                duplicated.get(0).atlasPreviewPoint()));
        final ManualWarpException rejected = assertThrows(ManualWarpException.class,
                () -> new BoundaryWarpSolver().solveSafestStep(
                        request(duplicated, List.of(), Optional.empty())));
        assertEquals(ManualWarpSafetyGate.CONTROL_TOPOLOGY,
                rejected.safetyReport().orElseThrow().gate());
        assertTrue(rejected.getCause() instanceof RuntimeException,
                "retain the underlying numerical/input cause for diagnosis");
        assertTrue(!rejected.technicalDetail().isBlank());
    }

    @Test
    void sameDensityResuggestionUsesTheExactInstalledOuterGroupAsBaseline() {
        final BoundaryWarpSolver solver = new BoundaryWarpSolver();
        final BoundaryWarpCandidate installed = solver.solve(
                request(manualMatches(), List.of(), Optional.empty()));
        final BoundaryWarpRequest fresh = request(List.of(),
                installed.validatedWarp().controls(),
                Optional.of(installed.validatedWarp()));

        final BoundaryWarpRequest resuggested = solver.suggest(fresh,
                installed.replacementControls().size());

        final List<ManualWarpControl> controls = installed
                .replacementControls().stream()
                .sorted(java.util.Comparator.comparing(
                        ManualWarpControl::id)).toList();
        final List<BoundaryWarpBaselinePoint> baseline = resuggested
                .baselinePoints();
        assertEquals(controls.size(), baseline.size());
        for (final BoundaryWarpBaselinePoint point : baseline) {
            final ManualWarpControl control = controls.stream()
                    .filter(value -> value.id().equals(point.controlId())).findFirst().orElseThrow();
            assertPoint(control.sourcePoint(), point.sourcePoint(), 0);
            assertPoint(control.targetPoint(), point.targetPoint(), 0);
            assertPoint(point.targetPoint(), resuggested.matches().stream()
                    .filter(match -> match.id().equals(point.matchId())).findFirst().orElseThrow()
                    .atlasPreviewPoint(), 0);
        }
        assertThrows(ManualWarpException.class, () -> solver.suggest(fresh, 4));
    }

    @Test
    void automaticSnapKeepsManualOffEdgeTargetIdsBaselinesAndExclusions() {
        final var solver = new BoundaryWarpSolver();
        var draft = request(matches(atlasPoints(), atlasPoints()), List.of(), Optional.empty());
        final var changed = new ArrayList<>(draft.matches());
        changed.set(1, changed.get(1).withTissuePoint(new Point2D(56, 44)));
        changed.set(3, changed.get(3).withIncluded(false));
        final var deleted = changed.get(4);
        changed.set(4, new BoundaryFitMatch(deleted.id(), deleted.atlasPreviewPoint(), deleted.tissuePreviewPoint(), BoundaryFitMatchOrigin.DELETED, false));
        draft = draft.withMatches(changed);
        final var snapped = solver.snapToTissue(draft, java.util.Set.of(changed.get(1).id()));
        assertEquals(draft.baselinePoints(), snapped.baselinePoints());
        assertEquals(draft.matches().stream().map(BoundaryFitMatch::id).toList(), snapped.matches().stream().map(BoundaryFitMatch::id).toList());
        assertEquals(changed.get(1).tissuePreviewPoint(), snapped.matches().get(1).tissuePreviewPoint());
        assertEquals(changed.get(3), snapped.matches().get(3));
        assertEquals(changed.get(4), snapped.matches().get(4));
        assertEquals(tissuePoints().get(0), snapped.matches().get(0).tissuePreviewPoint());
        assertEquals(snapped, solver.snapToTissue(draft, java.util.Set.of(changed.get(1).id())));
    }

    @Test
    void automaticSnapRejectsCrossedOrDuplicatedManualConstraints() {
        final var solver = new BoundaryWarpSolver();
        var draft = request(manualMatches(), List.of(), Optional.empty());
        final var crossed = new ArrayList<>(draft.matches());
        crossed.set(1, crossed.get(1).withTissuePoint(tissuePoints().get(4)));
        crossed.set(4, crossed.get(4).withTissuePoint(tissuePoints().get(1)));
        final var ids = draft.matches().stream().map(BoundaryFitMatch::id).collect(java.util.stream.Collectors.toSet());
        final var invalid = draft.withMatches(crossed);
        assertThrows(IllegalArgumentException.class, () -> solver.snapToTissue(invalid, ids));
        crossed.set(4, crossed.get(4).withTissuePoint(crossed.get(1).tissuePreviewPoint()));
        final var duplicate = draft.withMatches(crossed);
        assertThrows(IllegalArgumentException.class, () -> solver.snapToTissue(duplicate, ids));
    }

    @Test
    void automaticSnapFitsNonuniformBoundaryAcrossSectionModesAndReflection() {
        final var solver = new BoundaryWarpSolver();
        for (final var mode : ReviewSectionMode.values()) {
            for (final boolean reflected : new boolean[]{false, true}) {
                final var atlas = reflected ? mirrored(atlasPoints()) : atlasPoints();
                final var tissue = new ArrayList<>(tissuePoints());
                tissue.set(2, new Point2D(33, 91)); // contraction beside outward expansion
                final var target = reflected ? mirrored(tissue) : tissue;
                final var orientation = reflected ? AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT
                        : AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT;
                final var draft = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT, orientation, mode,
                        atlas, target, matches(atlas, atlas), List.of(), Optional.empty());
                final var snapped = solver.snapToTissue(draft, java.util.Set.of());
                final var result = solver.solveStrict(snapped);
                assertTrue(result.completesRequestedWarp());
                assertTrue(BoundaryArcConstraints.maximumResidual(snapped, result.validatedWarp()) <= BoundaryArcConstraints.AUDIT_TOLERANCE);
                for (final var match : snapped.matches())
                    assertPoint(match.tissuePreviewPoint(), result.validatedWarp().apply(draft.targetSide(),
                            draft.baselineFor(match.id()).sourcePoint()), 1e-6);
            }
        }
    }

    @Test
    void automaticCurrentBorderModeMatchesResetThenDragManualCurve() {
        final var solver = new BoundaryWarpSolver();
        for (final var mode : ReviewSectionMode.values()) {
            for (final boolean reflected : new boolean[]{false, true}) {
                final var atlas = reflected ? mirrored(atlasPoints()) : atlasPoints();
                final var tissue = reflected ? mirrored(tissuePoints()) : tissuePoints();
                final var orientation = reflected
                        ? AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT
                        : AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT;
                final var reset = matches(atlas, atlas).stream()
                        .map(match -> new BoundaryFitMatch(
                                match.id(), match.atlasPreviewPoint(),
                                match.atlasPreviewPoint(),
                                BoundaryFitMatchOrigin.CURRENT_BORDER, true))
                        .toList();
                final var draft = requestFor(
                        ManualHemisphereWarp2D.AtlasSide.LEFT, orientation, mode,
                        atlas, tissue, reset, List.of(), Optional.empty());
                final var snapped = solver.snapToTissue(draft, java.util.Set.of());
                final var manuallyDragged = snapped.matches().stream()
                        .map(match -> new BoundaryFitMatch(
                                match.id(), match.atlasPreviewPoint(),
                                match.tissuePreviewPoint(),
                                BoundaryFitMatchOrigin.CURRENT_BORDER,
                                match.included()))
                        .toList();
                final var manual = solver.solveStrict(
                        snapped.withMatches(manuallyDragged)).validatedWarp();
                final var automatic = solver.solveAutomatic(
                        snapped, () -> false, BoundaryArcFitMode.CURRENT_BORDER)
                        .validatedWarp();

                for (int y = 35; y < HEIGHT; y += 29) {
                    for (int x = 25; x < WIDTH - 20; x += 31) {
                        assertPoint(
                                manual.apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                                        new Point2D(x, y)),
                                automatic.apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                                        new Point2D(x, y)),
                                1e-7);
                    }
                }
            }
        }
    }

    @Test
    void automaticSnapFitsConcaveOutlineAndCanRefineAnExistingWarp() {
        final var solver = new BoundaryWarpSolver();
        final var atlas = new ArrayList<>(atlasPoints());
        atlas.set(3, new Point2D(48, 150));
        final var tissue = new ArrayList<>(atlas);
        tissue.set(1, new Point2D(56, 45));
        tissue.set(3, new Point2D(50, 150));
        tissue.set(5, new Point2D(68, 261));
        final var draft = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                atlas, tissue, matches(atlas, atlas), List.of(), Optional.empty());
        final var snapped = solver.snapToTissue(draft, java.util.Set.of());
        final var fitted = solver.solveStrict(snapped).validatedWarp();
        assertTrue(BoundaryArcConstraints.maximumResidual(snapped, fitted) <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        final var nextTissue = new ArrayList<>(tissue);
        nextTissue.set(3, new Point2D(51, 150));
        final var next = requestFor(draft.targetSide(), draft.orientation(), draft.sectionMode(),
                tissue, nextTissue, matches(tissue, tissue), fitted.controls(), Optional.of(fitted));
        final var resnapped = solver.snapToTissue(next, java.util.Set.of());
        final var refined = solver.solveStrict(resnapped).validatedWarp();
        assertTrue(BoundaryArcConstraints.maximumResidual(resnapped, refined) <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        assertEquals(next.baselinePoints(), resnapped.baselinePoints());
    }

    @Test
    void practicalBorderSolveKeepsExactDotsAndUsesADistinctCandidateIdentity() {
        final var request = request(manualMatches(), List.of(), Optional.empty());
        final var solver = new BoundaryWarpSolver();
        final var strict = solver.solveStrict(request);
        final var practical = solver.solveStrict(
                request, () -> false, BoundaryArcFitMode.PRACTICAL_BORDER);

        assertNotEquals(strict.inputHash(), practical.inputHash());
        assertTrue(practical.inputHash().matches("[0-9a-f]{64}"));
        assertTrue(BoundaryArcConstraints.maximumResidual(request, practical.validatedWarp(),
                BoundaryArcFitMode.PRACTICAL_BORDER)
                <= BoundaryArcConstraints.auditTolerance(BoundaryArcFitMode.PRACTICAL_BORDER));
        for (final var match : request.matches()) {
            if (match.included()) {
                assertPoint(match.tissuePreviewPoint(), practical.validatedWarp().apply(
                        request.targetSide(), request.baselineFor(match.id()).sourcePoint()), 1e-6);
            }
        }
        assertTrue(practical.validatedWarp().diagnostics().minimumJacobianDeterminant() > 0);
    }

    @Test
    void strictBorderKeepsDeepNonidentityPriorWhileMovingItsOuterEdge() {
        final var interior = identityInteriorControls().stream()
                .map(c -> new ManualWarpControl(c.id(), c.atlasSide(), c.origin(), c.groupId(),
                        c.sourcePoint(), new Point2D(c.sourcePoint().x() + 4, c.sourcePoint().y() + 2)))
                .toList();
        final var prior = ManualHemisphereWarp2D.fit(interior,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                MIDLINE, WIDTH, HEIGHT);
        final var priorSnapshot = prior.snapshot();
        final var currentEdge = atlasPoints().stream()
                .map(p -> prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, p)).toList();
        final var wantedEdge = shifted(currentEdge, -2, 0);
        final var request = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                currentEdge, wantedEdge, matches(currentEdge, wantedEdge), prior.controls(),
                Optional.of(prior));
        final var locality = new StrictBorderLocality(request);
        final var sourceMesh = prior.snapshot().sides().stream()
                .filter(s -> s.atlasSide() == ManualHemisphereWarp2D.AtlasSide.LEFT)
                .findFirst().orElseThrow();
        final var coreWitnesses = sourceMesh.triangles().stream()
                .filter(t -> locality.triangleOutsideBand(
                        sourceMesh.vertices().get(t.a()).source(),
                        sourceMesh.vertices().get(t.b()).source(),
                        sourceMesh.vertices().get(t.c()).source()))
                .flatMap(t -> {
                    final var a = sourceMesh.vertices().get(t.a()).source();
                    final var b = sourceMesh.vertices().get(t.b()).source();
                    final var c = sourceMesh.vertices().get(t.c()).source();
                    return java.util.stream.Stream.of(a, b, c,
                            new Point2D((a.x() + b.x() + c.x()) / 3,
                                    (a.y() + b.y() + c.y()) / 3));
                }).distinct().toList();
        assertTrue(!coreWitnesses.isEmpty());
        final var deep = coreWitnesses.stream()
                .filter(p -> Math.hypot(prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, p).x() - p.x(),
                        prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, p).y() - p.y()) > 1)
                .findFirst().orElseThrow(() -> new AssertionError(
                        "The protected core needs a previously deformed witness"));
        final var before = prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, deep);
        final var result = new BoundaryWarpSolver().solveStrict(request).validatedWarp();
        for (var witness : coreWitnesses)
            assertPoint(prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, witness),
                    result.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, witness), 1e-6);
        assertPoint(before, result.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, deep), 1e-6);
        assertPoint(wantedEdge.get(3), result.apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                request.baselineFor("manual-3").sourcePoint()), 1e-6);
        assertTrue(BoundaryArcConstraints.maximumResidual(request, result)
                <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        final var restored = ManualHemisphereWarp2D.restore(result.snapshot());
        assertPoint(before, restored.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, deep), 1e-6);
        final var nextEdge = atlasPoints().stream()
                .map(p -> result.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, p)).toList();
        final var nextTargets = shifted(nextEdge, -1, 0);
        final var nextRequest = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                nextEdge, nextTargets, matches(nextEdge, nextTargets), result.controls(),
                Optional.of(result));
        final var refined = new BoundaryWarpSolver().solveStrict(nextRequest).validatedWarp();
        for (var witness : coreWitnesses)
            assertPoint(prior.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, witness),
                    refined.apply(ManualHemisphereWarp2D.AtlasSide.LEFT, witness), 1e-6);
        assertPoint(nextTargets.get(3), refined.apply(ManualHemisphereWarp2D.AtlasSide.LEFT,
                nextRequest.baselineFor("manual-3").sourcePoint()), 1e-6);
        final var auditChecks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> ManualHemisphereWarp2D.auditStrictBorderCore(result, locality,
                        () -> auditChecks.incrementAndGet() >= 4));
        assertEquals(priorSnapshot, prior.snapshot(), "The installed prior remains unchanged");
    }

    @Test
    void largeHalfBorderFitsAllTargetsWithoutMovingDeepInterior() {
        // Analytic, tilted half-ellipse: large endpoint moves exercise the
        // transition mesh independently of any research image or atlas asset.
        final var samples = new ArrayList<BoundaryFitSample>();
        for (int i = 0; i <= 200; i++) {
            final double theta = Math.PI / 2 + Math.PI * i / 200;
            final double y = 1200 + 1050 * Math.sin(theta);
            final double x = 1700 + 1400 * Math.cos(theta) - .05 * (y - 1200);
            samples.add(new BoundaryFitSample(new Point2D(x, y),
                    new Point2D(Math.cos(theta), Math.sin(theta))));
        }
        final var pairs = new ArrayList<BoundaryFitMatch>();
        for (int i = 0; i < 24; i++) {
            final var p = samples.get((int) Math.round(i * 200.0 / 23)).point();
            final var target = new Point2D(
                    p.x() + (i == 0 ? -70 : i == 23 ? 8 : 6 * Math.sin(i)),
                    p.y() + (i == 0 ? -30 : i == 23 ? -80 : 6 * Math.cos(i)));
            pairs.add(new BoundaryFitMatch("auto-" + i, p, target,
                    BoundaryFitMatchOrigin.AUTO_SUGGESTED, true));
        }
        final var request = new BoundaryWarpRequest(1, ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                samples, samples, pairs, List.of(), Optional.empty(),
                new ManualHemisphereWarp2D.MidlineSegment(
                        new Point2D(1900, 0), new Point2D(1800, 2399)), 2000, 2400,
                new ManualWarpPrecondition(HASH, HASH, Optional.empty(), false,
                        Optional.empty(), Optional.empty()), HASH, HASH);
        final var candidate = new BoundaryWarpSolver().solveAutomatic(
                request, () -> false, BoundaryArcFitMode.CURRENT_BORDER);
        final var warp = candidate.validatedWarp();
        assertEquals(1.0, candidate.safeStepFraction());
        assertEquals(pairs, request.matches(), "Calculation must retain every requested target");
        for (var pair : pairs)
            assertPoint(pair.tissuePreviewPoint(), warp.apply(request.targetSide(),
                    request.baselineFor(pair.id()).sourcePoint()), 1e-6);
        assertTrue(BoundaryArcConstraints.maximumResidual(request, warp, BoundaryArcFitMode.CURRENT_BORDER)
                <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        assertTrue(warp.diagnostics().minimumJacobianDeterminant() > 0);
        final var restored = ManualHemisphereWarp2D.restore(warp.snapshot());
        for (double x = 1300; x <= 1600; x += 50)
            for (double y = 900; y <= 1500; y += 100) {
                final var deep = new Point2D(x, y);
                assertPoint(deep, warp.apply(request.targetSide(), deep), 1e-9);
                assertPoint(deep, restored.apply(request.targetSide(), deep), 1e-9);
            }
    }

    @Test
    void excludedUnsampledExteriorExtremumIsInsideTheFreshWorkspace() {
        final var arc = new ArrayList<>(atlasPoints());
        arc.add(3, new Point2D(-70, 120));
        final var pairs = new ArrayList<>(matches(atlasPoints(), shifted(atlasPoints(), -1, 0)));
        pairs.set(2, pairs.get(2).withIncluded(false));
        pairs.set(3, pairs.get(3).withIncluded(false));
        final var request = requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.HALF,
                arc, arc, pairs, List.of(), Optional.empty());
        final var candidate = new BoundaryWarpSolver().solveStrict(request, () -> false,
                BoundaryArcFitMode.CURRENT_BORDER);
        assertEquals(5, candidate.includedMatchCount());
        assertTrue(candidate.completesRequestedWarp());
        assertTrue(BoundaryArcConstraints.maximumResidual(request, candidate.validatedWarp(),
                BoundaryArcFitMode.CURRENT_BORDER) <= BoundaryArcConstraints.AUDIT_TOLERANCE);
        assertEquals(pairs, request.matches());
    }

    @Test
    void identityCoreReferenceAndSplitEdgesSurviveRetryAndRemainCancellable() {
        final var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        final var locality = new StrictBorderLocality(
                request(manualMatches(), List.of(), Optional.empty()), cancelled::get);
        final var points = List.of(new Point2D(130, 100), new Point2D(160, 100), new Point2D(160, 140));
        final var first = new ManualHemisphereWarp2D.SideSnapshot(
                ManualHemisphereWarp2D.AtlasSide.LEFT, ManualHemisphereWarp2D.ImageSide.IMAGE_LEFT,
                points, points.stream().map(p -> new ManualHemisphereWarp2D.VertexSnapshot(p, 0, 0, false)).toList(),
                List.of(new ManualHemisphereWarp2D.TriangleIndices(0, 1, 2)), List.of(), false);
        locality.captureReference(first);
        final var moved = new ManualHemisphereWarp2D.SideSnapshot(first.atlasSide(), first.imageSide(),
                first.polygon(), points.stream().map(p -> new ManualHemisphereWarp2D.VertexSnapshot(p, 8, 3, false)).toList(),
                first.triangles(), List.of(), false);
        locality.captureReference(moved);
        assertEquals(first, locality.reference().orElseThrow(), "A fitted guide cannot replace the original core");
        assertTrue(locality.inCore(new Point2D(150, 110)));
        assertTrue(locality.protectsEdge(new Point2D(140, 100), new Point2D(150, 100)));
        assertTrue(!locality.inCore(new Point2D(50, 140)));
        cancelled.set(true);
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> locality.inCore(new Point2D(150, 110)));
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> locality.protectsEdge(new Point2D(140, 100), new Point2D(150, 100)));
    }

    @Test
    void strictAutomaticFitCanBeCancelledBeforeItStarts() {
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> new BoundaryWarpSolver().solveStrict(request(manualMatches(), List.of(), Optional.empty()), () -> true));
    }

    @Test
    void cancellationDuringNonlinearIterationsStopsTheCompleteFit() {
        final var checks = new java.util.concurrent.atomic.AtomicInteger();
        final var request = request(manualMatches(), List.of(), Optional.empty());
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> new BoundaryWarpSolver().solveStrict(request, () -> checks.incrementAndGet() >= 5));
        assertEquals(5, checks.get(), "cancellation should escape the influence search immediately");
        assertTrue(request.priorWarp().isEmpty());
    }

    @Test
    void automaticActionDoesNotClaimAnUnchangedSeparatedBorderAsSuccess() {
        final var current = manualMatches().stream().map(m -> new BoundaryFitMatch(m.id(),
                m.atlasPreviewPoint(), m.atlasPreviewPoint(), BoundaryFitMatchOrigin.CURRENT_BORDER, true)).toList();
        final var request = request(current, List.of(), Optional.empty());
        for (final var mode : List.of(
                BoundaryArcFitMode.CURRENT_BORDER, BoundaryArcFitMode.PRACTICAL_BORDER)) {
            final var failure = assertThrows(IllegalArgumentException.class,
                    () -> new BoundaryWarpSolver().solveAutomatic(request, () -> false, mode));
            assertTrue(failure.getMessage().contains("No boundary movement"), failure.getMessage());
        }
    }

    @Test
    void retainedBoundaryHonorsCancellationBeforeRebuilding() {
        final var request = request(manualMatches(), List.of(), Optional.empty());
        final var warp = new BoundaryWarpSolver().solveStrict(request).validatedWarp();
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> ManualHemisphereWarp2D.retainBoundary(warp, request.targetSide(),
                        BoundaryArcConstraints.retentionChains(request, warp), () -> true));
    }

    private static BoundaryWarpRequest request(
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp) {
        return requestFor(ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL, atlasPoints(), tissuePoints(), matches,
                priorControls, priorWarp);
    }

    private static BoundaryWarpRequest requestFor(
            final ManualHemisphereWarp2D.AtlasSide side,
            final AtlasOrientation orientation,
            final ReviewSectionMode sectionMode,
            final List<Point2D> atlas,
            final List<Point2D> tissue,
            final List<BoundaryFitMatch> matches,
            final List<ManualWarpControl> priorControls,
            final Optional<ManualHemisphereWarp2D> priorWarp) {
        return new BoundaryWarpRequest(7, side, orientation, sectionMode,
                samples(atlas), samples(tissue), matches,
                priorControls, priorWarp, MIDLINE, WIDTH, HEIGHT,
                new ManualWarpPrecondition(HASH, HASH, Optional.empty(),
                        false, Optional.empty(), priorWarp.map(warp ->
                        warp.diagnostics().contentSha256())),
                HASH, HASH);
    }

    private static List<BoundaryFitMatch> manualMatches() {
        return matches(atlasPoints(), tissuePoints());
    }

    private static List<BoundaryFitMatch> matches(
            final List<Point2D> atlas,
            final List<Point2D> tissue) {
        final List<BoundaryFitMatch> result = new ArrayList<>();
        for (int index = 0; index < atlas.size(); index++) {
            result.add(match("manual-" + index,
                    atlas.get(index), tissue.get(index)));
        }
        return List.copyOf(result);
    }

    private static List<Point2D> mirrored(final List<Point2D> points) {
        return points.stream().map(point -> new Point2D(
                WIDTH - 1.0 - point.x(), point.y())).toList();
    }

    private static List<Point2D> shifted(
            final List<Point2D> points, final double dx, final double dy) {
        return points.stream().map(point -> new Point2D(
                point.x() + dx, point.y() + dy)).toList();
    }

    private static List<Point2D> ellipsePoints(
            final Point2D centre,
            final double radiusX,
            final double radiusY,
            final int count) {
        final List<Point2D> result = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            final double angle = 2 * Math.PI * index / count;
            result.add(new Point2D(
                    centre.x() + radiusX * Math.cos(angle),
                    centre.y() + radiusY * Math.sin(angle)));
        }
        return List.copyOf(result);
    }

    private static BoundaryFitMatch match(
            final String id, final Point2D atlas, final Point2D tissue) {
        return new BoundaryFitMatch(id, atlas, tissue,
                BoundaryFitMatchOrigin.USER_PLACED, true);
    }

    private static List<Point2D> atlasPoints() {
        return List.of(
                new Point2D(100, 28), new Point2D(58, 46),
                new Point2D(30, 92), new Point2D(20, 150),
                new Point2D(34, 216), new Point2D(70, 260),
                new Point2D(112, 272));
    }

    private static List<Point2D> tissuePoints() {
        return List.of(
                new Point2D(100, 24), new Point2D(55, 43),
                new Point2D(26, 90), new Point2D(16, 150),
                new Point2D(30, 219), new Point2D(68, 264),
                new Point2D(112, 276));
    }

    private static List<BoundaryFitSample> samples(
            final List<Point2D> points) {
        final Point2D centre = new Point2D(105, 150);
        return points.stream().map(point -> new BoundaryFitSample(point,
                new Point2D(point.x() - centre.x(),
                        point.y() - centre.y()))).toList();
    }

    private static List<ManualWarpControl> identityInteriorControls() {
        final List<Point2D> points = List.of(
                new Point2D(112, 92), new Point2D(148, 96),
                new Point2D(115, 202), new Point2D(150, 206));
        final List<ManualWarpControl> result = new ArrayList<>();
        for (int index = 0; index < points.size(); index++) {
            final Point2D point = points.get(index);
            result.add(new ManualWarpControl("grid-" + index,
                    ManualHemisphereWarp2D.AtlasSide.LEFT,
                    ManualWarpControlOrigin.REGULAR_INTERIOR_GRID,
                    "regular-interior-grid", point, point));
        }
        return List.copyOf(result);
    }

    private static void assertPoint(
            final Point2D expected, final Point2D actual,
            final double tolerance) {
        assertEquals(expected.x(), actual.x(), tolerance);
        assertEquals(expected.y(), actual.y(), tolerance);
    }
}
