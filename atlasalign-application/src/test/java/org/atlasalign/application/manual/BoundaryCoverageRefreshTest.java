package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class BoundaryCoverageRefreshTest {
    private static final String HASH = "a".repeat(64);
    private static final List<BoundaryFitSample> OLD = samples(new double[][] {
            {150,20}, {40,20}, {20,100}, {30,200}});
    private static final List<BoundaryFitSample> COMPLETE = samples(new double[][] {
            {150,20}, {40,20}, {20,100}, {30,200}, {70,240}, {130,210}, {190,250}});

    @Test void generatedPointsRedistributeByLengthIncludingLowerEndpoint() {
        final var solver = new BoundaryWarpSolver();
        final var old = solver.suggest(request(OLD, "legacy-exterior", List.of(), Optional.empty()), 24);
        final var updated = solver.refreshCoverage(old, request(COMPLETE, "full-exterior", List.of(), Optional.empty()), Set.of());
        assertEquals(24, updated.matches().size());
        assertEquals(old.matches().stream().map(BoundaryFitMatch::id).toList(),
                updated.matches().stream().map(BoundaryFitMatch::id).toList());
        assertTrue(updated.matches().stream().anyMatch(m -> m.atlasPreviewPoint().equals(new Point2D(190,250))));
        assertTrue(updated.matches().stream().allMatch(BoundaryFitMatch::included));
        assertEquals(updated, solver.refreshCoverage(updated, request(COMPLETE, "full-exterior", List.of(), Optional.empty()), Set.of()));
    }

    @Test void authoredPointsAndExclusionsRetainEveryCoordinateAndIdentity() {
        final var solver = new BoundaryWarpSolver();
        var old = solver.suggest(request(OLD, "legacy-exterior", List.of(), Optional.empty()), 8);
        final var changes = new ArrayList<>(old.matches());
        changes.set(2, new BoundaryFitMatch(changes.get(2).id(), changes.get(2).atlasPreviewPoint(),
                new Point2D(18,48), BoundaryFitMatchOrigin.USER_PLACED, true));
        changes.set(3, changes.get(3).withIncluded(false));
        old = old.withMatches(changes);
        final var updated = solver.refreshCoverage(old, request(COMPLETE, "full-exterior", List.of(), Optional.empty()), Set.of(changes.get(2).id()));
        for (int index : new int[] {2,3}) {
            final var match = changes.get(index);
            assertEquals(match, updated.matches().stream().filter(m -> m.id().equals(match.id())).findFirst().orElseThrow());
            assertEquals(old.baselineFor(match.id()), updated.baselineFor(match.id()));
        }
        assertNotEquals(solver.preview(old).inputHash(), solver.preview(updated).inputHash());
    }

    @Test void installedBaselineCanGainMissingLowerAnchorsWithoutChangingOldControls() {
        final var source = List.of(new Point2D(150,20), new Point2D(40,20), new Point2D(20,100), new Point2D(30,200));
        final var controls = new ArrayList<ManualWarpControl>();
        final var matches = new ArrayList<BoundaryFitMatch>();
        for (int i = 0; i < source.size(); i++) {
            controls.add(new ManualWarpControl("control-" + i, ManualHemisphereWarp2D.AtlasSide.LEFT,
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR, BoundaryWarpSolver.GROUP_ID, source.get(i), source.get(i)));
            matches.add(new BoundaryFitMatch("saved-" + i, source.get(i), source.get(i), BoundaryFitMatchOrigin.USER_PLACED, true));
        }
        final var warp = ManualHemisphereWarp2D.fit(controls, AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                ReviewSectionMode.FULL, midline(), 400, 300);
        final var old = request(OLD, "legacy-exterior", matches, Optional.of(warp));
        final var solver = new BoundaryWarpSolver();
        final var updated = solver.refreshCoverage(old, request(COMPLETE, "full-exterior", List.of(), Optional.of(warp)), Set.of());
        assertTrue(updated.matches().size() > old.matches().size());
        assertEquals(warp, updated.priorWarp().orElseThrow());
        for (final var match : old.matches()) assertEquals(old.baselineFor(match.id()), updated.baselineFor(match.id()));
        for (final var base : updated.baselinePoints()) assertEquals(base.targetPoint(), warp.apply(updated.targetSide(), base.sourcePoint()));
        final var candidate = solver.solveStrict(updated, () -> false, BoundaryArcFitMode.CURRENT_BORDER);
        assertEquals(updated.matches().size(), candidate.includedMatchCount());
    }

    @Test void capacityFailurePreservesOriginalAndHashCoversExcludedTopology() {
        final var solver = new BoundaryWarpSolver();
        var old = solver.suggest(request(OLD, "legacy-exterior", List.of(), Optional.empty()), 48);
        final var matches = old.matches().stream().map(m -> new BoundaryFitMatch(m.id(), m.atlasPreviewPoint(),
                m.tissuePreviewPoint(), BoundaryFitMatchOrigin.USER_PLACED, true)).toList();
        old = old.withMatches(matches);
        final var original = old;
        assertThrows(ManualWarpException.class, () -> solver.refreshCoverage(original,
                request(COMPLETE, "full-exterior", List.of(), Optional.empty()), Set.of()));
        assertEquals(matches, original.matches());
        final var excluded = new ArrayList<>(matches);
        excluded.set(1, excluded.get(1).withIncluded(false));
        assertNotEquals(solver.preview(original).inputHash(), solver.preview(original.withMatches(excluded)).inputHash());
    }

    @Test void automaticSnappingKeepsLowerTargetsOnTheirAssignedJoinedSide() {
        final var tissue = samples(new double[][] {{100,10},{200,10},{300,10},{300,260},
                {200,260},{100,260},{10,200},{10,50}});
        final var base = request(COMPLETE, "full-exterior", List.of(), Optional.empty());
        final var draft = new BoundaryWarpRequest(base.contentRevision(),base.targetSide(),base.orientation(),base.sectionMode(),
                base.atlasBoundary(),tissue,List.of(),List.of(),base.priorControls(),base.priorWarp(),base.mappedAtlasMidline(),
                base.previewWidth(),base.previewHeight(),base.precondition(),base.sourceHash(),base.atlasHash(),base.exteriorArcs(),Map.of());
        final var solver = new BoundaryWarpSolver();
        final var snapped = solver.snapToTissue(solver.suggest(draft,4),Set.of());
        assertTrue(snapped.matches().stream().allMatch(m -> snapped.mappedAtlasMidline().signedDistance(m.tissuePreviewPoint()) > 0),
                "Independent lower endpoints must not snap across the joined anatomical midline");
    }

    private static BoundaryWarpRequest request(List<BoundaryFitSample> contour, String id,
            List<BoundaryFitMatch> matches, Optional<ManualHemisphereWarp2D> prior) {
        final var arc = new BoundaryExteriorArc(id, contour, false);
        final var tissue = new ArrayList<BoundaryFitSample>();
        for (int i=0;i<120;i++) {
            final double angle=2*Math.PI*i/120;
            tissue.add(new BoundaryFitSample(new Point2D(105+90*Math.cos(angle),145+125*Math.sin(angle)),
                    new Point2D(Math.cos(angle),Math.sin(angle))));
        }
        return new BoundaryWarpRequest(7, ManualHemisphereWarp2D.AtlasSide.LEFT,
                AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT, ReviewSectionMode.FULL,
                contour, tissue, matches, prior.map(ManualHemisphereWarp2D::controls).orElse(List.of()), prior,
                midline(), 400, 300, new ManualWarpPrecondition(HASH,HASH,Optional.empty(),false,Optional.empty(),
                        prior.map(w->w.diagnostics().contentSha256())), HASH,HASH,List.of(arc));
    }
    private static ManualHemisphereWarp2D.MidlineSegment midline() {
        return new ManualHemisphereWarp2D.MidlineSegment(new Point2D(199.5,0),new Point2D(199.5,299));
    }
    private static List<BoundaryFitSample> samples(double[][] points) {
        return Arrays.stream(points).map(p->new BoundaryFitSample(new Point2D(p[0],p[1]),
                new Point2D(p[0]-105,p[1]-145))).toList();
    }
}
