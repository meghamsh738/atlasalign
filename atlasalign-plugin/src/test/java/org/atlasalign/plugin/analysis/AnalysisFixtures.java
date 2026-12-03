package org.atlasalign.plugin.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.core.StackPlaneLabel;

final class AnalysisFixtures {
    private AnalysisFixtures() { }
    static final class Source implements SourcePixelReader {
        boolean changed;
        int reads;
        final SourceImageSnapshot identity;
        Source() {
            final List<StackPlaneLabel> labels = new ArrayList<>();
            for (int t = 1; t <= 2; t++) for (int z = 1; z <= 40; z++) for (int c = 1; c <= 3; c++)
                labels.add(new StackPlaneLabel(true, "C" + c + " Z" + z + " T" + t));
            identity = new SourceImageSnapshot(new SourceImageMetadata(80, 70, 3, 40, 2, 16,
                    List.of("red", "green", "blue"), labels, new CalibrationMetadata(.5, .75, 2, 3, "um", "s")), "1".repeat(64));
        }
        public SourceImageSnapshot snapshot() { return changed ? new SourceImageSnapshot(identity.metadata(), "2".repeat(64)) : identity; }
        public PixelBlock readPlane(final int c, final int z, final int t, final Bounds b) {
            reads++; final short[] pixels = new short[b.pixelCount()];
            for (int y = 0; y < b.height(); y++) for (int x = 0; x < b.width(); x++) pixels[y * b.width() + x] = value(c, z, t, b.minimumX() + x, b.minimumY() + y);
            return new UnsignedShortBlock(b.width(), b.height(), pixels);
        }
        static short value(final int c, final int z, final int t, final int x, final int y) { return (short) (c * 10000 + z * 100 + t * 10 + x + y); }
    }
    static AnalysisRoi.Part rectangle(final String id, final RoiPartOperation operation, final double x, final double y, final double endX, final double endY) {
        return new AnalysisRoi.Part(id, operation, List.of(new AnalysisRoi.Vertex("a", x, y), new AnalysisRoi.Vertex("b", endX, y),
                new AnalysisRoi.Vertex("c", endX, endY), new AnalysisRoi.Vertex("d", x, endY)));
    }
    static AnalysisJob job(final Source source, final String id, final AnalysisSelection.Mode mode) {
        final var outer = rectangle("outer", RoiPartOperation.ADD, 30, 40, 34, 44);
        final var hole = rectangle("hole", RoiPartOperation.SUBTRACT, 31, 41, 33, 43);
        final var roi = new AnalysisRoi("dg", "DG example", ReviewerRoiSide.BILATERAL, List.of(outer, hole), Map.of(), List.of(), "Synthetic test polygon");
        return new AnalysisJob(AnalysisJob.SCHEMA, id, "fixture", "section-1", "Synthetic full-resolution source", source.identity,
                new AnalysisJob.SourceContext("", "0", "0", "", "", 0, 0), 2, 4, false,
                new AnalysisSelection(mode, List.of(new AnalysisSelection.Channel(3, "Marker B"), new AnalysisSelection.Channel(1, "Marker A")), 3,
                        mode == AnalysisSelection.Mode.STACK_3D ? 34 : 3, 2), List.of(roi), true,
                List.of(new ObjectCentre("object-1", 30, 40, 2), new ObjectCentre("excluded-hole", 32, 42, 2), new ObjectCentre("outside-Z", 30, 40, 0)), "Known synthetic centres", "Known fixture Z spacing");
    }
}
