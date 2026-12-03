package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.review.ReviewController;
import org.atlasalign.plugin.review.SelectedAtlasContour;
import org.atlasalign.plugin.review.SelectedAtlasRegion;
import org.atlasalign.plugin.source.SourceCoordinateMapping;

/** Creates or resumes a native-pixel HIP regional count job for one section. */
public final class RegionalCountService {

    /**
     * Reuses a same-key section proposal, or captures and atomically saves a
     * new proposal. An existing different-key record is preserved and fails
     * closed so prior reviewer edits are not overwritten.
     */
    public synchronized RegionalCountJob openOrCapture(final Path sectionDirectory,
            final String inputKey, final ReviewController controller,
            final SourcePixelReader nativeSectionReader,
            final SourceCoordinateMapping mapping, final String animalId,
            final String sectionId, final String sourceTitle,
            final AnalysisJob.SourceContext reviewedSourceContext,
            final AnalysisSelection selection, final DetectionPreset preset)
            throws IOException {
        final Path directory = writableDirectory(sectionDirectory);
        final Path record = directory.resolve(RegionalCountJob.FILE_NAME);
        if (Files.exists(record)) {
            return reopen(directory, inputKey, nativeSectionReader, mapping);
        }
        final RegionalCountJob created = capture(inputKey, controller,
                nativeSectionReader, mapping, animalId, sectionId, sourceTitle,
                reviewedSourceContext, selection, preset, directory);
        created.save(directory);
        return created;
    }

    /** Opens a saved sidecar against the verified current native section crop. */
    public synchronized RegionalCountJob reopen(final Path sectionDirectory,
            final String expectedInputKey, final SourcePixelReader nativeSectionReader,
            final SourceCoordinateMapping mapping) throws IOException {
        final Path directory = writableDirectory(sectionDirectory);
        final Path file = directory.resolve(RegionalCountJob.FILE_NAME);
        if (!Files.isRegularFile(file)) throw new IOException("This section has no saved regional-count proposal");
        final RegionalCountJob.Snapshot saved = RegionalCountJob.loadSnapshot(file);
        if (!saved.provenance().inputKey().equals(requireInputKey(expectedInputKey))) {
            throw new IOException("The saved regional-count proposal belongs to different section inputs or a different preset; its edits were preserved.");
        }
        if (!saved.analysisJob().source().equals(nativeSectionReader.snapshot())) {
            throw new IOException("Native section pixels or calibration changed; the saved regional-count proposal was preserved.");
        }
        if (!saved.provenance().sourceMappingIdentity().equals(mapping.identity())) {
            throw new IOException("The verified source-to-native mapping changed; the saved regional-count proposal was preserved.");
        }
        try {
            return new RegionalCountJob(saved.analysisJob(), saved.preset(), saved.sides(),
                    saved.provenance(), saved.runs(), nativeSectionReader, mapping, directory);
        } catch (IllegalArgumentException error) {
            throw new IOException("The saved regional-count proposal does not match the verified native source.", error);
        }
    }

    /** Captures editable HIP outlines without accepting or saving the alignment. */
    public RegionalCountJob capture(final String inputKey,
            final ReviewController controller, final SourcePixelReader nativeSectionReader,
            final SourceCoordinateMapping mapping, final String animalId,
            final String sectionId, final String sourceTitle,
            final AnalysisJob.SourceContext reviewedSourceContext,
            final AnalysisSelection selection, final DetectionPreset preset)
            throws IOException {
        return capture(inputKey, controller, nativeSectionReader, mapping,
                animalId, sectionId, sourceTitle, reviewedSourceContext,
                selection, preset, Path.of(".").toAbsolutePath());
    }

    private RegionalCountJob capture(final String inputKey,
            final ReviewController controller, final SourcePixelReader nativeSectionReader,
            final SourceCoordinateMapping mapping, final String animalId,
            final String sectionId, final String sourceTitle,
            final AnalysisJob.SourceContext reviewedSourceContext,
            final AnalysisSelection selection, final DetectionPreset preset,
            final Path sectionDirectory) throws IOException {
        Objects.requireNonNull(controller, "controller");
        Objects.requireNonNull(nativeSectionReader, "nativeSectionReader");
        Objects.requireNonNull(mapping, "mapping");
        Objects.requireNonNull(reviewedSourceContext, "reviewedSourceContext");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(preset, "preset");
        if (controller.isClosed()) throw new IllegalStateException("The reviewed section is closed");

        final AlignmentReviewState state = controller.state();
        final var reviewedSnapshot = state.basis().sourceSnapshot();
        final var reviewedMetadata = reviewedSnapshot.metadata();
        final int parentX = reviewedSourceContext.parentOffsetX();
        final int parentY = reviewedSourceContext.parentOffsetY();
        if ((long) parentX + reviewedMetadata.width() > mapping.reviewedWidth()
                || (long) parentY + reviewedMetadata.height() > mapping.reviewedHeight()) {
            throw new IllegalArgumentException("Reviewed section crop is outside the verified parent-image mapping");
        }
        final SourcePixelReader.Bounds reviewedSectionBounds = new SourcePixelReader.Bounds(
                parentX, parentY, reviewedMetadata.width(), reviewedMetadata.height());
        final SourcePixelReader.Bounds nativeSectionBounds = mapping.toNativeBounds(reviewedSectionBounds);
        final var nativeSnapshot = nativeSectionReader.snapshot();
        final var nativeMetadata = nativeSnapshot.metadata();
        if (nativeMetadata.width() != nativeSectionBounds.width()
                || nativeMetadata.height() != nativeSectionBounds.height()) {
            throw new IllegalArgumentException("Native section reader dimensions do not match the verified mapped section crop");
        }
        if (mapping.reviewedWidth() < reviewedSectionBounds.maximumXExclusive()
                || mapping.reviewedHeight() < reviewedSectionBounds.maximumYExclusive()
                || mapping.nativeWidth() < nativeSectionBounds.maximumXExclusive()
                || mapping.nativeHeight() < nativeSectionBounds.maximumYExclusive()) {
            throw new IllegalArgumentException("Source-coordinate mapping dimensions do not contain the reviewed and native section crops");
        }
        selection.validateAgainst(nativeMetadata);

        final AtlasCoronalPlane plane = controller.exportPreviewPlane();
        if (plane.zeroBasedAnteriorPosteriorIndex()
                != state.content().coronalLevel().zeroBasedAnteriorPosteriorIndex()) {
            throw new IllegalStateException("Wait for the current verified Allen plane before preparing regional counts");
        }
        final SelectedAtlasRegion hip = controller.resolveExactAtlasRegion("HIP")
                .orElseThrow(() -> new IOException("The verified Allen ontology does not contain the exact HIP region"));
        final var outputSides = sidesForVisibleSection(state);
        final List<AnalysisRoi> regions = new ArrayList<>();
        final List<RegionalCountSide> sideRecords = new ArrayList<>();
        for (final SideTarget target : outputSides) {
            final boolean[] mask = hipMask(plane, hip, target.atlasSide());
            final List<SelectedAtlasContour.BoundaryRing> rings =
                    SelectedAtlasContour.traceBoundaryRings(mask, plane.width(), plane.height());
            if (rings.isEmpty()) {
                throw new IOException("Allen HIP has no pixels on the selected " + target.visibleSide().name().toLowerCase().replace('_', ' ') + " at this plane");
            }
            final String roiId = "allen-hip-" + target.visibleSide().name().toLowerCase().replace('_', '-');
            final String roiName = "HIP · " + target.visibleSide().name().toLowerCase().replace('_', ' ');
            final List<AnalysisRoi.Part> parts = mapRings(rings, target.atlasSide(),
                    state, mapping, reviewedSectionBounds, nativeSectionBounds);
            final String biology = target.biologicalSide() == ReviewerRoiSide.UNKNOWN
                    ? "biological side unknown" : "biological side " + target.biologicalSide().displayName();
            final String guide = "Verified Allen HIP region " + hip.rootRegionId()
                    + " (" + hip.acronym() + "); visible "
                    + target.visibleSide().name().toLowerCase().replace('_', ' ')
                    + "; " + biology + "; atlas=" + state.basis().atlas().identitySha256()
                    + "; AP=" + plane.zeroBasedAnteriorPosteriorIndex()
                    + "; review revision=" + state.contentRevision()
                    + "; source mapping=" + mapping.identity();
            regions.add(new AnalysisRoi(roiId, roiName, target.biologicalSide(),
                    parts.stream().filter(p -> p.operation() == RoiPartOperation.ADD).toList(),
                    java.util.Map.of(),
                    parts.stream().filter(p -> p.operation() == RoiPartOperation.SUBTRACT).toList(),
                    guide));
            sideRecords.add(new RegionalCountSide(roiId, target.visibleSide(),
                    target.atlasSide(), target.biologicalSide(), hip.rootRegionId(),
                    hip.acronym(), hip.name()));
        }

        final var nativeContext = new AnalysisJob.SourceContext(
                reviewedSourceContext.path(), Integer.toString(mapping.seriesIndex()),
                Integer.toString(mapping.nativeResolutionIndex()),
                reviewedSourceContext.parentTitle(), "", nativeSectionBounds.minimumX(),
                nativeSectionBounds.minimumY());
        final boolean accepted = controller.isAccepted();
        final var registration = controller.registrationInput();
        final var planeContext = new AlignmentPlaneContext(
                state.basis().atlas().identitySha256(), nativeSnapshot.pixelSha256(),
                state.contentRevision(), plane.zeroBasedAnteriorPosteriorIndex(),
                state.content().atlasPlaneTilt().sagittalDegrees(),
                state.content().atlasPlaneTilt().horizontalDegrees(),
                registration.channel(), registration.slice(), registration.frame());
        final AnalysisJob job = new AnalysisJob(AnalysisJob.SCHEMA, java.util.UUID.randomUUID().toString(),
                animalId, sectionId, sourceTitle, nativeSnapshot, nativeContext,
                state.contentRevision(), 0, accepted, selection, regions,
                false, List.of(), "", "", planeContext);
        preset.verifyInputCompatibility(job);
        final RegionalCountJob.CaptureProvenance provenance = RegionalCountJob.provenance(
                requireInputKey(inputKey), state, reviewedSourceContext, mapping,
                nativeSectionBounds, hip.rootRegionId(), hip.acronym(), accepted,
                nativeMetadata);
        final RegionalCountJob result = new RegionalCountJob(job, preset, sideRecords,
                provenance, List.of(), nativeSectionReader, mapping, sectionDirectory);
        validateGeneratedOutlines(job, sideRecords);
        return result;
    }

    static List<SideTarget> sidesForVisibleSection(final AlignmentReviewState state) {
        final var content = state.content();
        final var orientation = content.orientation();
        final boolean lateralityKnown = orientation.confirmed();
        if (content.reviewSectionMode() != ReviewSectionMode.HALF) {
            final AtlasSide leftAtlas = AtlasSide.LEFT;
            final AtlasSide rightAtlas = AtlasSide.RIGHT;
            return List.of(targetFor(leftAtlas, orientation, lateralityKnown),
                    targetFor(rightAtlas, orientation, lateralityKnown));
        }
        final SectionGeometry geometry = state.basis().proposal().geometry().geometry();
        return List.of(targetForHalf(geometry, orientation,
                content.observedHemisphere()));
    }

    static SideTarget targetForHalf(final SectionGeometry geometry,
            final org.atlasalign.application.AtlasOrientation orientation,
            final org.atlasalign.application.ObservedAnatomicalHemisphere observedHemisphere) {
        final AtlasSide visibleAtlasSide = HalfFitSideSuggestion.atlasSideFor(
                geometry, orientation, observedHemisphere).orElseThrow(
                () -> new IllegalArgumentException("Choose and confirm the visible half before preparing HIP counts"));
        final RegionalCountSide.VisibleSide visibleSide = switch (geometry) {
            case IMAGE_LEFT_HALF -> RegionalCountSide.VisibleSide.IMAGE_LEFT;
            case IMAGE_RIGHT_HALF -> RegionalCountSide.VisibleSide.IMAGE_RIGHT;
            default -> imageSideFor(visibleAtlasSide, orientation.reflected());
        };
        // A fit-side suggestion from image geometry plus confirmed orientation
        // selects which atlas half to display. It does not identify the tissue's
        // biological hemisphere while the reviewer still says UNSURE.
        final ReviewerRoiSide biological = orientation.confirmed()
                && observedHemisphere
                        != org.atlasalign.application.ObservedAnatomicalHemisphere.UNSURE
                ? (visibleAtlasSide == AtlasSide.LEFT ? ReviewerRoiSide.LEFT : ReviewerRoiSide.RIGHT)
                : ReviewerRoiSide.UNKNOWN;
        return new SideTarget(visibleAtlasSide, visibleSide, biological);
    }

    private static SideTarget targetFor(final AtlasSide atlasSide,
            final org.atlasalign.application.AtlasOrientation orientation,
            final boolean lateralityKnown) {
        final ReviewerRoiSide biologicalSide = lateralityKnown
                ? (atlasSide == AtlasSide.LEFT ? ReviewerRoiSide.LEFT : ReviewerRoiSide.RIGHT)
                : ReviewerRoiSide.UNKNOWN;
        return new SideTarget(atlasSide, imageSideFor(atlasSide, orientation.reflected()), biologicalSide);
    }

    private static RegionalCountSide.VisibleSide imageSideFor(final AtlasSide atlasSide,
            final boolean reflected) {
        final boolean appearsLeft = (atlasSide == AtlasSide.LEFT) != reflected;
        return appearsLeft ? RegionalCountSide.VisibleSide.IMAGE_LEFT
                : RegionalCountSide.VisibleSide.IMAGE_RIGHT;
    }

    private static boolean[] hipMask(final AtlasCoronalPlane plane,
            final SelectedAtlasRegion hip, final AtlasSide side) {
        final int[] labels = plane.annotationId();
        final int width = plane.width();
        final boolean[] selected = new boolean[labels.length];
        for (int y = 0; y < plane.height(); y++) {
            for (int x = 0; x < width; x++) {
                final boolean atlasLeft = 2L * x < width;
                selected[y * width + x] = hip.contains(labels[y * width + x])
                        && (side == AtlasSide.LEFT ? atlasLeft : !atlasLeft);
            }
        }
        return selected;
    }

    private static List<AnalysisRoi.Part> mapRings(
            final List<SelectedAtlasContour.BoundaryRing> rings,
            final AtlasSide atlasSide, final AlignmentReviewState state,
            final SourceCoordinateMapping mapping,
            final SourcePixelReader.Bounds reviewedSectionBounds,
            final SourcePixelReader.Bounds nativeSectionBounds) {
        final List<AnalysisRoi.Part> parts = new ArrayList<>();
        int ringIndex = 0;
        for (final var ring : rings) {
            final List<Point2D> previewPath = state.mapAtlasPathToPreview(atlasSide,
                    ring.vertices(), true);
            final List<AnalysisRoi.Vertex> vertices = new ArrayList<>();
            int vertexIndex = 0;
            for (final Point2D previewPoint : previewPath) {
                final Point2D reviewedLocal = state.basis().previewMapping()
                        .previewToSource(previewPoint);
                final Point2D reviewedParent = new Point2D(
                        reviewedLocal.x() + reviewedSectionBounds.minimumX(),
                        reviewedLocal.y() + reviewedSectionBounds.minimumY());
                final Point2D nativeParent = mapping.toNativePixel(reviewedParent);
                final Point2D nativeLocal = new Point2D(
                        nativeParent.x() - nativeSectionBounds.minimumX(),
                        nativeParent.y() - nativeSectionBounds.minimumY());
                vertices.add(new AnalysisRoi.Vertex(
                        String.format(java.util.Locale.ROOT, "ring-%03d-vertex-%05d", ringIndex, vertexIndex++),
                        nativeLocal.x(), nativeLocal.y()));
            }
            final String partId = String.format(java.util.Locale.ROOT, "ring-%03d", ringIndex++);
            parts.add(new AnalysisRoi.Part(partId,
                    ring.hole() ? RoiPartOperation.SUBTRACT : RoiPartOperation.ADD,
                    vertices));
        }
        if (parts.stream().noneMatch(part -> part.operation() == RoiPartOperation.ADD)) {
            throw new IllegalArgumentException("HIP outline has no exterior component");
        }
        return List.copyOf(parts);
    }

    private static void validateGeneratedOutlines(final AnalysisJob job,
            final List<RegionalCountSide> sides) {
        RegionalCountJob.validateNativeSupport(job, sides, java.util.Set.of());
    }

    private static String requireInputKey(final String key) {
        if (key == null || !key.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Regional count input key must be a SHA-256 value");
        }
        return key;
    }

    private static Path writableDirectory(final Path directory) throws IOException {
        final Path checked = Objects.requireNonNull(directory, "sectionDirectory").toAbsolutePath();
        Files.createDirectories(checked);
        if (!Files.isDirectory(checked) || !Files.isWritable(checked)) {
            throw new IOException("Choose an existing writable regional-count section folder");
        }
        return checked;
    }

    record SideTarget(AtlasSide atlasSide,
            RegionalCountSide.VisibleSide visibleSide,
            ReviewerRoiSide biologicalSide) { }
}
