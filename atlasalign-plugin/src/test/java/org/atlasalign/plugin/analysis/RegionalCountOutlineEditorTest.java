package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.junit.jupiter.api.Test;

final class RegionalCountOutlineEditorTest {
    @Test
    void movingVertexPreservesRegionPartAndVertexIdentity() {
        final AnalysisRoi source = region(List.of(
                new AnalysisRoi.Vertex("a", 2, 3),
                new AnalysisRoi.Vertex("b", 10, 3),
                new AnalysisRoi.Vertex("c", 10, 11),
                new AnalysisRoi.Vertex("d", 2, 11)));
        final List<AnalysisRoi.Part> originalOutline = source.outline();

        final AnalysisRoi updated = RegionalCountOutlineEditor.moveVertex(
                List.of(source), "hip-left", 1, "hip-outline", "b",
                12, 4, 20, 20).get(0);

        assertEquals(source.id(), updated.id());
        assertEquals(source.name(), updated.name());
        assertEquals(source.side(), updated.side());
        assertEquals(source.outline().get(0).operation(),
                updated.outline().get(0).operation());
        assertEquals(List.of("a", "b", "c", "d"), updated.outline().get(0)
                .vertices().stream().map(AnalysisRoi.Vertex::id).toList());
        assertEquals(new AnalysisRoi.Vertex("b", 12, 4),
                updated.outline().get(0).vertices().get(1));
        assertEquals(originalOutline, source.outline(),
                "draft edits must not mutate the saved source outline");
    }

    @Test
    void insertedAndRemovedVerticesKeepFinishedPolygonValid() {
        final AnalysisRoi source = region(List.of(
                new AnalysisRoi.Vertex("a", 2, 3),
                new AnalysisRoi.Vertex("b", 10, 3),
                new AnalysisRoi.Vertex("c", 10, 11)));

        final AnalysisRoi inserted = RegionalCountOutlineEditor.insertVertex(
                List.of(source), "hip-left", 1, "hip-outline", "a",
                6, 2, 20, 20).get(0);
        final var insertedVertices = inserted.outline().get(0).vertices();
        assertEquals(4, insertedVertices.size());
        assertEquals("a", insertedVertices.get(0).id());
        assertEquals(6, insertedVertices.get(1).x());
        assertEquals(2, insertedVertices.get(1).y());
        assertNotEquals("b", insertedVertices.get(1).id());
        assertEquals("b", insertedVertices.get(2).id());

        final AnalysisRoi removed = RegionalCountOutlineEditor.removeVertex(
                List.of(inserted), "hip-left", 1, "hip-outline",
                insertedVertices.get(1).id()).get(0);
        assertEquals(3, removed.outline().get(0).vertices().size());
        assertThrows(IllegalArgumentException.class, () ->
                RegionalCountOutlineEditor.removeVertex(
                        List.of(removed), "hip-left", 1, "hip-outline", "a"));
    }

    @Test
    void selectedPlaneEditStaysInItsPerSliceOverride() {
        final AnalysisRoi base = region(List.of(
                new AnalysisRoi.Vertex("a", 2, 3),
                new AnalysisRoi.Vertex("b", 10, 3),
                new AnalysisRoi.Vertex("c", 10, 11)));
        final AnalysisRoi.Part override = new AnalysisRoi.Part("hip-outline",
                RoiPartOperation.ADD, List.of(
                        new AnalysisRoi.Vertex("a", 3, 4),
                        new AnalysisRoi.Vertex("b", 11, 4),
                        new AnalysisRoi.Vertex("c", 11, 12)));
        final AnalysisRoi withOverride = new AnalysisRoi(base.id(), base.name(),
                base.side(), base.outline(), Map.of(2, List.of(override)),
                base.exclusions(), base.guideDescription());

        final AnalysisRoi updated = RegionalCountOutlineEditor.moveVertex(
                List.of(withOverride), "hip-left", 2, "hip-outline", "b",
                12, 5, 20, 20).get(0);

        assertEquals(base.outline(), updated.outline());
        assertEquals(new AnalysisRoi.Vertex("b", 12, 5),
                updated.perSliceOutlines().get(2).get(0).vertices().get(1));
    }

    private static AnalysisRoi region(final List<AnalysisRoi.Vertex> vertices) {
        final AnalysisRoi.Part part = new AnalysisRoi.Part("hip-outline",
                RoiPartOperation.ADD, vertices);
        return new AnalysisRoi("hip-left", "HIP · image left",
                ReviewerRoiSide.LEFT, List.of(part), Map.of(), List.of(),
                "Independent outline");
    }
}
