package org.atlasalign.plugin.analysis.cci;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.application.analysis.cci.CciGeometry.Midline;
import org.atlasalign.application.analysis.cci.CciGeometry.MirroredShape;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.application.analysis.cci.CciMeasurements.Compartment;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentGeometry;
import org.atlasalign.application.analysis.cci.CciMeasurements.CciSection;
import org.atlasalign.application.analysis.cci.CciMeasurements.Side;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SamplingPlan;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionState;

/** Atomic, versioned local persistence and CSV export for reviewed CCI work. */
public final class CciWorkspaceStore {

    public static final String SCHEMA = "atlasalign-cci-workspace-v3";
    public static final String V2_SCHEMA = "atlasalign-cci-workspace-v2";
    public static final String LEGACY_SCHEMA = "atlasalign-cci-workspace-v1";
    public static final long MAXIMUM_FILE_BYTES = 64L * 1024 * 1024;
    private static final ObjectMapper JSON = JsonMapper.builder()
            .disable(com.fasterxml.jackson.databind.MapperFeature.AUTO_DETECT_IS_GETTERS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    public enum AnatomyStatus {
        VISIBLE_BOUNDARY,
        UNCERTAIN_BOUNDARY,
        NOT_ASSESSED
    }

    /** The actual source plane that was traced, distinct from serial-section position. */
    public record SourcePlane(int channel, int slice, int frame,
            org.atlasalign.plugin.analysis.AnalysisJob.SourceContext context) {
        public SourcePlane {
            if (channel < 1 || slice < 1 || frame < 1) throw new IllegalArgumentException("Invalid C/Z/T plane");
            Objects.requireNonNull(context, "source context");
        }
    }

    public record TraceDraft(Compartment compartment, String role, String mode,
            String operation, List<org.atlasalign.application.analysis.cci.CciGeometry.Point> points,
            org.atlasalign.application.analysis.cci.CciGeometry.Point rectangleStart,
            org.atlasalign.application.analysis.cci.CciGeometry.Point midlineStart) {
        public TraceDraft {
            Objects.requireNonNull(compartment); Objects.requireNonNull(role);
            Objects.requireNonNull(mode); Objects.requireNonNull(operation); points = List.copyOf(points);
        }
    }

    public record EditingState(TraceDraft active, List<TraceDraft> retained) {
        public EditingState { Objects.requireNonNull(active); retained = List.copyOf(retained); }
    }

    /** Exact identity required before an unfinished trace can be reopened. */
    public record SourceBinding(String sourcePixelSha256, int width, int height,
            org.atlasalign.core.CalibrationMetadata calibration,
            SourcePlane sourcePlane) {
        public SourceBinding {
            if (Objects.requireNonNull(sourcePixelSha256, "sourcePixelSha256").isBlank()
                    || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid unfinished CCI source binding");
            }
            Objects.requireNonNull(calibration, "calibration");
            Objects.requireNonNull(sourcePlane, "sourcePlane");
        }
    }

    /**
     * A recoverable editor snapshot, deliberately separate from Draft and SamplingPlan,
     * whose constructors enforce valid scientific identity and spacing.
     */
    public record UnfinishedRecoveryDraft(int formatVersion,
            SourceBinding source, String animalIdText, String sectionIdText,
            int order, org.atlasalign.application.analysis.cci.CciMeasurements.Side injuredSide,
            org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionState entryState,
            String sampledPositionText, String opticalZStepText,
            String cutThicknessText, boolean anatomyReviewed,
            AnatomyStatus anatomyStatus,
            org.atlasalign.application.analysis.cci.CciSeriesMeasurements.Method samplingMethod,
            String intervalText, boolean completeCoverage,
            Map<Compartment, GeometryData> compartments,
            CciPlaneReview planeReview) {
        public static final int CURRENT_FORMAT_VERSION = 1;

        public UnfinishedRecoveryDraft {
            if (formatVersion != CURRENT_FORMAT_VERSION) {
                throw new IllegalArgumentException("Unsupported unfinished CCI recovery version");
            }
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(animalIdText, "animalIdText");
            Objects.requireNonNull(sectionIdText, "sectionIdText");
            if (order < 1) throw new IllegalArgumentException("Section order must be positive");
            Objects.requireNonNull(injuredSide, "injuredSide");
            Objects.requireNonNull(entryState, "entryState");
            Objects.requireNonNull(sampledPositionText, "sampledPositionText");
            Objects.requireNonNull(opticalZStepText, "opticalZStepText");
            Objects.requireNonNull(cutThicknessText, "cutThicknessText");
            Objects.requireNonNull(anatomyStatus, "anatomyStatus");
            Objects.requireNonNull(samplingMethod, "samplingMethod");
            Objects.requireNonNull(intervalText, "intervalText");
            compartments = copyCompartments(compartments);
            planeReview = Objects.requireNonNullElseGet(planeReview, CciPlaneReview::unchecked);
        }
    }

    /** Optional geometry is represented by null here for portable JSON. */
    public record GeometryData(Shape originalReferenceGeometry,
            MirroredShape referenceMirror, Shape observedInjuredFootprint,
            Shape artifactExclusions, Midline currentMidline,
            MirroredShape artifactExclusionMirror,
            Shape lesionOrCavity) {
        public GeometryData {
            if (referenceMirror != null
                    && artifactExclusionMirror != null
                    && !referenceMirror.midline().equals(
                            artifactExclusionMirror.midline())) {
                throw new IllegalArgumentException(
                        "Reference and artifact geometry must share a midline");
            }
        }

        CompartmentGeometry toDomain() {
            if (referenceMirror == null || observedInjuredFootprint == null
                    || artifactExclusionMirror == null) {
                throw new IllegalArgumentException(
                        "Finish the reference, mirror, observed footprint, and artifact geometry before measuring");
            }
            if (originalReferenceGeometry == null
                    || !originalReferenceGeometry.equals(
                            referenceMirror.sourceGeometry())
                    || (artifactExclusions != null
                            && !artifactExclusions.equals(
                                    artifactExclusionMirror.sourceGeometry()))
                    || (currentMidline != null
                            && !currentMidline.equals(
                                    referenceMirror.midline()))) {
                throw new IllegalArgumentException(
                        "Regenerate the mirrored geometry after editing its source or midline");
            }
            return new CompartmentGeometry(referenceMirror,
                    observedInjuredFootprint, artifactExclusionMirror,
                    Optional.ofNullable(lesionOrCavity));
        }

        boolean untouched() {
            return referenceMirror == null && artifactExclusionMirror == null && currentMidline == null
                    && empty(originalReferenceGeometry) && empty(observedInjuredFootprint)
                    && empty(artifactExclusions) && empty(lesionOrCavity);
        }

        private static boolean empty(Shape shape) { return shape == null || shape.isEmpty(); }

        static GeometryData fromDomain(CompartmentGeometry geometry) {
            return new GeometryData(
                    geometry.referenceMirror().sourceGeometry(),
                    geometry.referenceMirror(),
                    geometry.observedInjuredFootprint(),
                    geometry.artifactExclusionMirror().sourceGeometry(),
                    geometry.referenceMirror().midline(),
                    geometry.artifactExclusionMirror(),
                    geometry.lesionOrCavity().orElse(null));
        }
    }

    public record Draft(String animalId, String sectionId, int order,
            Side injuredSide, Double sampledSectionPositionMicrons,
            Double opticalZStepMicrons, Double cutSectionThicknessMicrons,
            int sourceWidth, int sourceHeight,
            org.atlasalign.core.CalibrationMetadata sourceCalibration,
            String sourcePixelSha256, SourcePlane sourcePlane, boolean anatomyReviewed,
            AnatomyStatus anatomyStatus,
            Map<Compartment, GeometryData> compartments, CciPlaneReview planeReview) {
        public Draft(String animalId, String sectionId, int order,
                Side injuredSide, Double sampledSectionPositionMicrons,
                Double opticalZStepMicrons, Double cutSectionThicknessMicrons,
                int sourceWidth, int sourceHeight,
                org.atlasalign.core.CalibrationMetadata sourceCalibration,
                String sourcePixelSha256, SourcePlane sourcePlane, boolean anatomyReviewed,
                AnatomyStatus anatomyStatus, Map<Compartment, GeometryData> compartments) {
            this(animalId, sectionId, order, injuredSide, sampledSectionPositionMicrons,
                    opticalZStepMicrons, cutSectionThicknessMicrons, sourceWidth, sourceHeight,
                    sourceCalibration, sourcePixelSha256, sourcePlane, anatomyReviewed,
                    anatomyStatus, compartments, CciPlaneReview.unchecked());
        }
        public Draft {
            requireText(animalId, "animalId");
            requireText(sectionId, "sectionId");
            if (order < 1 || sourceWidth <= 0 || sourceHeight <= 0) {
                throw new IllegalArgumentException(
                        "Draft order and source dimensions must be positive");
            }
            Objects.requireNonNull(injuredSide, "injuredSide");
            requireOptional(sampledSectionPositionMicrons,
                    "sampledSectionPositionMicrons", true);
            requireOptional(opticalZStepMicrons, "opticalZStepMicrons", false);
            requireOptional(cutSectionThicknessMicrons,
                    "cutSectionThicknessMicrons", false);
            Objects.requireNonNull(sourceCalibration, "sourceCalibration");
            Objects.requireNonNull(sourcePlane, "sourcePlane");
            if (Objects.requireNonNull(sourcePixelSha256,
                    "sourcePixelSha256").isBlank()) {
                throw new IllegalArgumentException(
                        "Source pixel identity is required");
            }
            Objects.requireNonNull(anatomyStatus, "anatomyStatus");
            compartments = copyCompartments(compartments);
            planeReview = Objects.requireNonNullElseGet(planeReview, CciPlaneReview::unchecked);
            if (planeReview.plane() != null && !planeReview.plane().sourcePixelSha256().equals(sourcePixelSha256))
                throw new IllegalArgumentException("Plane review belongs to a different source image");
        }

        public Draft withPlaneReview(CciPlaneReview review) {
            return new Draft(animalId, sectionId, order, injuredSide, sampledSectionPositionMicrons,
                    opticalZStepMicrons, cutSectionThicknessMicrons, sourceWidth, sourceHeight,
                    sourceCalibration, sourcePixelSha256, sourcePlane, anatomyReviewed, anatomyStatus, compartments, review);
        }

        public CciSection toDomain() {
            final EnumMap<Compartment, CompartmentGeometry> converted =
                    new EnumMap<>(Compartment.class);
            compartments.forEach((compartment, geometry) -> {
                Objects.requireNonNull(geometry, "compartment geometry");
                // Saving a hemisphere workspace also retains the untouched cortex controls.
                // An authored but unfinished compartment still fails instead of being discarded.
                if (!geometry.untouched()) converted.put(compartment, geometry.toDomain());
            });
            return new CciSection(animalId, sectionId, order, injuredSide,
                    sampledSectionPositionMicrons, opticalZStepMicrons,
                    cutSectionThicknessMicrons, sourceWidth, sourceHeight,
                    sourceCalibration, converted);
        }

        public static Draft from(CciSection section, String sourcePixelSha256, SourcePlane sourcePlane,
                boolean anatomyReviewed, AnatomyStatus anatomyStatus) {
            final EnumMap<Compartment, GeometryData> converted =
                    new EnumMap<>(Compartment.class);
            section.compartments().forEach((compartment, geometry) ->
                    converted.put(compartment,
                            GeometryData.fromDomain(geometry)));
            return new Draft(section.animalId(), section.sectionId(),
                    section.order(), section.injuredSide(),
                    section.sampledSectionPositionMicrons(),
                    section.opticalZStepMicrons(),
                    section.cutSectionThicknessMicrons(), section.sourceWidth(),
                    section.sourceHeight(), section.sourceCalibration(),
                    sourcePixelSha256, sourcePlane, anatomyReviewed, anatomyStatus,
                    converted);
        }
    }

    public record SerialSection(String animalId, String sectionId, int order,
            Side injuredSide, Double sampledSectionPositionMicrons,
            SectionState state, Draft measuredDraft,
            boolean anatomyReviewed, AnatomyStatus anatomyStatus) {
        public SerialSection {
            requireText(animalId, "animalId");
            requireText(sectionId, "sectionId");
            if (order < 1) {
                throw new IllegalArgumentException(
                        "Section order must be positive");
            }
            Objects.requireNonNull(injuredSide, "injuredSide");
            requireOptional(sampledSectionPositionMicrons,
                    "sampledSectionPositionMicrons", true);
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(anatomyStatus, "anatomyStatus");
            if ((state == SectionState.MEASURED) != (measuredDraft != null)) {
                throw new IllegalArgumentException(
                        "Only measured section entries carry geometry");
            }
            if (measuredDraft != null && (!anatomyReviewed || !measuredDraft.anatomyReviewed()
                    || anatomyStatus != measuredDraft.anatomyStatus() || anatomyStatus == AnatomyStatus.NOT_ASSESSED))
                throw new IllegalArgumentException("Measured sections require an explicit anatomy review");
            if (measuredDraft != null
                    && (!measuredDraft.animalId().equals(animalId)
                            || !measuredDraft.sectionId().equals(sectionId)
                            || measuredDraft.order() != order
                            || measuredDraft.injuredSide() != injuredSide
                            || !Objects.equals(measuredDraft
                                    .sampledSectionPositionMicrons(),
                                    sampledSectionPositionMicrons))) {
                throw new IllegalArgumentException(
                        "Saved section and measurement identities must agree");
            }
        }

        public static SerialSection measured(Draft draft) {
            Objects.requireNonNull(draft, "draft");
            if (!draft.anatomyReviewed()) throw new IllegalArgumentException("Review the anatomy before recording a measured section");
            return new SerialSection(draft.animalId(), draft.sectionId(),
                    draft.order(), draft.injuredSide(),
                    draft.sampledSectionPositionMicrons(), SectionState.MEASURED,
                    draft, draft.anatomyReviewed(), draft.anatomyStatus());
        }

        public static SerialSection missing(String animalId, String sectionId,
                int order, Side injuredSide, Double positionMicrons,
                AnatomyStatus anatomyStatus) {
            return new SerialSection(animalId, sectionId, order, injuredSide,
                    positionMicrons, SectionState.MISSING, null, false,
                    anatomyStatus);
        }

        public static SerialSection failed(String animalId, String sectionId,
                int order, Side injuredSide, Double positionMicrons,
                AnatomyStatus anatomyStatus) {
            return new SerialSection(animalId, sectionId, order, injuredSide,
                    positionMicrons, SectionState.FAILED, null, false,
                    anatomyStatus);
        }
    }

    public record Document(String schema, Draft currentDraft,
            SamplingPlan samplingPlan, List<SerialSection> serialSections,
            EditingState editingState, UnfinishedRecoveryDraft recoveryDraft) {
        public Document(String schema, Draft currentDraft, SamplingPlan samplingPlan,
                List<SerialSection> serialSections, EditingState editingState) {
            this(schema, currentDraft, samplingPlan, serialSections, editingState, null);
        }

        public Document {
            if (!SCHEMA.equals(schema) && !V2_SCHEMA.equals(schema)
                    && !LEGACY_SCHEMA.equals(schema)) {
                throw new IllegalArgumentException(
                        "Unsupported CCI workspace schema");
            }
            schema = SCHEMA;
            if (recoveryDraft == null) {
                Objects.requireNonNull(currentDraft, "currentDraft");
                Objects.requireNonNull(samplingPlan, "samplingPlan");
            } else if (currentDraft != null || samplingPlan != null) {
                throw new IllegalArgumentException(
                        "Unfinished recovery must remain separate from validated draft and sampling records");
            }
            serialSections = List.copyOf(Objects.requireNonNull(
                    serialSections, "serialSections"));
            for (SerialSection section : serialSections) {
                Objects.requireNonNull(section, "serialSection");
            }
        }

        public static Document current(Draft draft, SamplingPlan plan) {
            return new Document(SCHEMA, draft, plan, List.of(), null);
        }

        public static Document unfinished(UnfinishedRecoveryDraft recovery,
                List<SerialSection> serialSections, EditingState editingState) {
            return new Document(SCHEMA, null, null, serialSections,
                    editingState, Objects.requireNonNull(recovery));
        }
    }

    public void save(Path destination, Document document) throws IOException {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(document, "document");
        final JsonNode payload = JSON.valueToTree(document);
        final byte[] payloadBytes = JSON.writeValueAsBytes(payload);
        final ObjectNode envelope = JSON.createObjectNode();
        envelope.put("schema", SCHEMA);
        envelope.put("payloadSha256", hash(payloadBytes));
        envelope.set("payload", payload);
        if (Files.exists(destination)) {
            final String priorSchema = JSON.readTree(destination.toFile()).path("schema").asText();
            if (LEGACY_SCHEMA.equals(priorSchema) || V2_SCHEMA.equals(priorSchema)) {
                final String backupMarker = LEGACY_SCHEMA.equals(priorSchema)
                        ? ".before-v2-" : ".before-v3-";
                Files.copy(destination, destination.resolveSibling(destination.getFileName()
                        + backupMarker + java.util.UUID.randomUUID() + ".bak"));
            }
        }
        atomicWrite(destination, JSON.writeValueAsBytes(envelope));
    }

    public Document load(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        if (Files.size(path) > MAXIMUM_FILE_BYTES) {
            throw new IOException("CCI workspace exceeds the supported file size");
        }
        try {
            final JsonNode root = JSON.readTree(Files.readAllBytes(path));
            final String schema = root.path("schema").asText();
            if (!SCHEMA.equals(schema) && !V2_SCHEMA.equals(schema)
                    && !LEGACY_SCHEMA.equals(schema)) {
                throw new IOException("Unsupported CCI workspace file");
            }
            final JsonNode payload = root.required("payload");
            final byte[] payloadBytes = JSON.writeValueAsBytes(payload);
            if (!hash(payloadBytes).equals(
                    root.path("payloadSha256").asText())) {
                throw new IOException("CCI workspace checksum mismatch");
            }
            return JSON.treeToValue(payload, Document.class);
        } catch (IllegalArgumentException error) {
            throw new IOException("Invalid CCI workspace", error);
        }
    }

    /** Evidence is captured with the calculation; historical sections are explicitly labelled. */
    public record PlaneEvidence(String animalId, String sectionId, int order, Side injuredSide,
            CciPlaneReview review, String status, String message) {
        public static PlaneEvidence capture(Draft draft, org.atlasalign.plugin.analysis.AlignmentPlaneContext current,
                boolean live) {
            final var review = draft.planeReview();
            final int z = draft.sourcePlane().slice(), t = draft.sourcePlane().frame();
            final var assessed = live ? current : review.plane();
            final String state = review.assessment() == CciPlaneReview.Assessment.NOT_CHECKED ? "NOT_CHECKED"
                    : !review.current(assessed, z, t) ? "STALE" : review.assessment().name();
            return new PlaneEvidence(draft.animalId(), draft.sectionId(), draft.order(), draft.injuredSide(), review,
                    live ? state : "HISTORICAL_" + state, review.warning(assessed, z, t)
                    + (live ? "" : " Historical assessment; current alignment was not reopened for this section."));
        }
    }

    public void exportSectionCsv(Path destination,
            List<org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentResult> results)
            throws IOException {
        exportSectionCsv(destination, results, List.of());
    }

    public void exportSectionCsv(Path destination,
            List<org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentResult> results,
            List<PlaneEvidence> planeEvidence) throws IOException {
        Objects.requireNonNull(results, "results");
        final StringBuilder csv = new StringBuilder();
        row(csv, "animal_id", "section_id", "order", "injured_side",
                "reference_side", "compartment", "sampled_position_um",
                "optical_z_step_um", "cut_thickness_um",
                "reference_pixels_before_exclusion",
                "reference_excluded_pixels", "reference_pixels",
                "reference_area_mm2", "reference_excluded_area_mm2",
                "observed_pixels_before_exclusion",
                "observed_excluded_pixels", "observed_pixels",
                "observed_area_mm2", "observed_excluded_area_mm2",
                "signed_paired_difference_pixels",
                "signed_paired_difference_mm2", "reviewed_mirror_pixels",
                "missing_within_mirror_excluded_pixels",
                "missing_within_mirror_excluded_area_mm2",
                "missing_within_mirror_pixels",
                "missing_within_mirror_area_mm2",
                "cavity_pixels_before_exclusion", "cavity_excluded_pixels",
                "cavity_excluded_area_mm2", "cavity_pixels",
                "cavity_area_mm2", "warnings", "plane_review_status", "plane_review_note",
                "atlas_level", "left_right_cutting_tilt_degrees", "top_bottom_cutting_tilt_degrees",
                "plane_alignment_revision", "plane_registration_czt", "plane_reviewed_at", "plane_review_user_notes",
                "plane_source_sha256", "plane_atlas_sha256");
        for (var result : results) {
            Objects.requireNonNull(result, "result");
            final PlaneEvidence evidence = planeEvidence.stream().filter(e -> e.animalId().equals(result.animalId())
                    && e.sectionId().equals(result.sectionId()) && e.order() == result.order()
                    && e.injuredSide() == result.injuredSide()).findFirst().orElse(null);
            final var plane = evidence == null ? null : evidence.review().plane();
            row(csv, result.animalId(), result.sectionId(), result.order(),
                    result.injuredSide(), result.referenceSide(),
                    result.compartment(), result.sampledSectionPositionMicrons(),
                    result.opticalZStepMicrons(),
                    result.cutSectionThicknessMicrons(),
                    result.referencePixelsBeforeExclusion(),
                    result.referenceExcludedPixels(), result.referencePixels(),
                    result.referenceAreaMm2(),
                    result.referenceExcludedAreaMm2(),
                    result.observedPixelsBeforeExclusion(),
                    result.observedExcludedPixels(), result.observedPixels(),
                    result.observedAreaMm2(),
                    result.observedExcludedAreaMm2(),
                    result.signedPairedDifferencePixels(),
                    result.signedPairedDifferenceMm2(),
                    result.reviewedMirrorPixels(),
                    result.missingWithinMirrorExcludedPixels(),
                    result.missingWithinMirrorExcludedAreaMm2(),
                    result.missingWithinMirrorPixels(),
                    result.missingWithinMirrorAreaMm2(),
                    result.cavityPixelsBeforeExclusion(),
                    result.cavityExcludedPixels(),
                    result.cavityExcludedAreaMm2(), result.cavityPixels(),
                    result.cavityAreaMm2(), String.join("; ",
                            result.warnings()), evidence == null ? "NOT_CHECKED" : evidence.status(),
                    evidence == null ? "No cutting-plane assessment recorded" : evidence.message(),
                    plane == null ? null : plane.atlasLevel(), plane == null ? null : plane.leftRightTiltDegrees(),
                    plane == null ? null : plane.topBottomTiltDegrees(), plane == null ? null : plane.alignmentRevision(),
                    plane == null ? "" : "C" + plane.registrationChannel() + "/Z" + plane.registrationSlice() + "/T" + plane.registrationFrame(),
                    evidence == null ? "" : evidence.review().reviewedAt(), evidence == null ? "" : evidence.review().notes(),
                    plane == null ? "" : plane.sourcePixelSha256(), plane == null ? "" : plane.atlasIdentitySha256());
        }
        atomicWrite(destination, csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void exportSeriesCsv(Path destination,
            List<org.atlasalign.application.analysis.cci.CciSeriesMeasurements.Summary> summaries)
            throws IOException {
        exportSeriesCsv(destination, summaries, List.of());
    }

    public void exportSeriesCsv(Path destination,
            List<org.atlasalign.application.analysis.cci.CciSeriesMeasurements.Summary> summaries,
            List<PlaneEvidence> planeEvidence) throws IOException {
        Objects.requireNonNull(summaries, "summaries");
        final StringBuilder csv = new StringBuilder();
        row(csv, "animal_id", "injured_side", "reference_side",
                "compartment", "method", "endpoint_convention", "status",
                "expected_sections", "measured_sections", "missing_sections",
                "failed_sections", "unrepresented_order_gaps",
                "integrated_adjacent_pairs", "single_reference_area_mm2",
                "single_observed_area_mm2", "single_signed_difference_mm2",
                "single_missing_within_mirror_area_mm2",
                "reference_volume_mm3", "observed_spared_volume_mm3",
                "signed_paired_difference_volume_mm3",
                "missing_within_mirror_volume_mm3",
                "observed_segment_reference_volume_mm3",
                "observed_segment_spared_volume_mm3",
                "observed_segment_signed_difference_volume_mm3",
                "observed_segment_missing_within_mirror_volume_mm3",
                "warnings", "cutting_plane_reviews", "cutting_plane_provenance_json");
        for (var summary : summaries) {
            Objects.requireNonNull(summary, "summary");
            row(csv, summary.animalId(), summary.injuredSide(),
                    summary.referenceSide(), summary.compartment(),
                    summary.method(), summary.endpointConvention(),
                    summary.status(), summary.expectedSectionCount(),
                    summary.measuredSectionCount(),
                    summary.missingSectionCount(), summary.failedSectionCount(),
                    summary.unrepresentedOrderGapCount(),
                    summary.integratedAdjacentPairCount(),
                    summary.singleSectionReferenceAreaMm2(),
                    summary.singleSectionObservedAreaMm2(),
                    summary.singleSectionSignedDifferenceMm2(),
                    summary.singleSectionMissingWithinMirrorAreaMm2(),
                    summary.referenceVolumeMm3(),
                    summary.observedSparedVolumeMm3(),
                    summary.signedPairedDifferenceVolumeMm3(),
                    summary.missingWithinMirrorVolumeMm3(),
                    summary.observedSegmentReferenceVolumeMm3(),
                    summary.observedSegmentSparedVolumeMm3(),
                    summary.observedSegmentSignedDifferenceVolumeMm3(),
                    summary.observedSegmentMissingWithinMirrorVolumeMm3(),
                    String.join("; ", summary.warnings()), planeEvidence.stream()
                            .filter(e -> e.animalId().equals(summary.animalId()) && e.injuredSide() == summary.injuredSide())
                            .map(e -> e.sectionId() + ": " + e.status() + " — " + e.message())
                            .collect(java.util.stream.Collectors.joining("; ")),
                    JSON.writeValueAsString(planeEvidence.stream()
                            .filter(e -> e.animalId().equals(summary.animalId()) && e.injuredSide() == summary.injuredSide()).toList()));
        }
        atomicWrite(destination, csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<Compartment, GeometryData> copyCompartments(
            Map<Compartment, GeometryData> compartments) {
        final EnumMap<Compartment, GeometryData> copy =
                new EnumMap<>(Compartment.class);
        Objects.requireNonNull(compartments, "compartments")
                .forEach((compartment, geometry) -> copy.put(
                        Objects.requireNonNull(compartment, "compartment"),
                        Objects.requireNonNull(geometry,
                                "compartment geometry")));
        return Collections.unmodifiableMap(copy);
    }

    private static void row(StringBuilder csv, Object... fields) {
        for (int index = 0; index < fields.length; index++) {
            if (index > 0) {
                csv.append(',');
            }
            final Object field = fields[index];
            if (field != null) {
                final String value = field.toString();
                csv.append('"').append(value.replace("\"", "\"\""))
                        .append('"');
            }
        }
        csv.append("\r\n");
    }

    private static void atomicWrite(Path destination, byte[] bytes)
            throws IOException {
        final Path path = destination.toAbsolutePath();
        final Path parent = path.getParent();
        if (parent == null) {
            throw new IOException("Choose a file inside an existing folder");
        }
        Files.createDirectories(parent);
        final Path temporary = Files.createTempFile(parent, ".cci-pending-",
                ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(bytes));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static void requireText(String value, String label) {
        if (Objects.requireNonNull(value, label).isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }

    private static void requireOptional(Double value, String label,
            boolean allowZero) {
        if (value != null && (!Double.isFinite(value)
                || (allowZero ? value < 0 : value <= 0))) {
            throw new IllegalArgumentException(label
                    + (allowZero ? " must be finite and non-negative"
                            : " must be finite and positive"));
        }
    }
}
