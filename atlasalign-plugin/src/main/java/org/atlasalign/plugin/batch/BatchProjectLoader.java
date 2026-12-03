package org.atlasalign.plugin.batch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ij.ImagePlus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.atlasalign.application.SlideSectionSuggester;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.SourceImageSnapshot;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.atlasalign.plugin.project.ReviewProjectStore;

/** Reconnects an autosaved queue to matching images already open in Fiji. */
public final class BatchProjectLoader {

    private record OpenSource(ImagePlus image, SourceImageSnapshot snapshot) {
    }

    public BatchProjectSession load(
            final Path projectFile,
            final List<ImagePlus> openImages) {
        final Path file = Objects.requireNonNull(projectFile, "projectFile")
                .toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException(
                    "Choose an existing AtlasAlign batch project file");
        }
        final List<OpenSource> open = List.copyOf(
                Objects.requireNonNull(openImages, "openImages")).stream()
                .filter(Objects::nonNull)
                .map(image -> new OpenSource(image,
                        new ImagePlusSourceImage(image).snapshot()))
                .toList();
        if (open.isEmpty()) {
            throw new IllegalArgumentException(
                    "Open the original batch image(s) in Fiji before resuming");
        }
        try {
            final ObjectMapper mapper = new ObjectMapper();
            final JsonNode root = mapper.readTree(file.toFile());
            final String schema = root.path("schema").asText();
            final boolean v1 = BatchProjectSession.LEGACY_SCHEMA.equals(schema);
            final boolean v2 = BatchProjectSession.V2_SCHEMA.equals(schema);
            final boolean current = BatchProjectSession.SCHEMA.equals(schema);
            if (!v1 && !v2 && !current) {
                throw new IllegalArgumentException(
                        "This is not a supported AtlasAlign batch project");
            }
            final Path currentFile = file.getParent().resolve(
                    BatchProjectSession.FILE_NAME);
            if (!current && file.getFileName().toString()
                    .equals(BatchProjectSession.FILE_NAME)) {
                throw new IllegalArgumentException(
                        "Keep the older batch filename so migration can write a separate v3 copy");
            }
            if (!current && Files.exists(currentFile)) {
                return load(currentFile, openImages);
            }
            if (v1 && file.getFileName().toString()
                    .equals(BatchProjectSession.V2_FILE_NAME)) {
                throw new IllegalArgumentException(
                        "Keep the legacy batch as batch-project.json so migration cannot overwrite it");
            }
            if (v1) {
                final Path v2File = file.getParent().resolve(
                        BatchProjectSession.V2_FILE_NAME);
                if (Files.isRegularFile(v2File)) {
                    return load(v2File, openImages);
                }
            }

            final Map<String, BatchSourceContext> sourceContexts =
                    loadSourceRecords(root, mapper, open);
            final List<BatchReviewItem> items = new ArrayList<>();
            for (final JsonNode saved : root.withArray("sections")) {
                final String sourceHash = saved.path(
                        "sourcePixelSha256").asText();
                final int sourceWidth = saved.path("sourceWidth").asInt();
                final int sourceHeight = saved.path("sourceHeight").asInt();
                final String sourceName = saved.path("sourceName").asText();
                final SourceImageSnapshot verifiedSource = mapper.treeToValue(
                        saved.path("verifiedSource"), SourceImageSnapshot.class);
                final BatchSourceContext source = resolveSectionSource(
                        saved.path("sourceId").asText(), sourceName,
                        verifiedSource, sourceWidth, sourceHeight,
                        sourceContexts, open);
                if (!verifiedSource.pixelSha256().equals(sourceHash)) {
                    throw new IllegalArgumentException(
                            "A saved section source hash does not match its verified source record");
                }
                final JsonNode bounds = saved.path("bounds");
                final List<Point2D> marker = new ArrayList<>();
                for (final JsonNode point : saved.withArray("markerVertices")) {
                    marker.add(new Point2D(point.path("x").asDouble(),
                            point.path("y").asDouble()));
                }
                final BatchReviewStatus savedStatus = BatchReviewStatus.valueOf(
                        saved.path("status").asText());
                final BatchReviewStatus restoredStatus = savedStatus
                        == BatchReviewStatus.COMPLETE && (!v1
                        || saved.path("statusDetail").asText()
                                .startsWith("Marked complete by reviewer"))
                        ? BatchReviewStatus.COMPLETE : BatchReviewStatus.PENDING;
                BatchSection section = new BatchSection(
                        saved.path("id").asText(), saved.path("name").asText(),
                        sourceName, sourceHash, sourceWidth, sourceHeight,
                        bounds.path("minimumX").asInt(),
                        bounds.path("minimumY").asInt(),
                        bounds.path("width").asInt(),
                        bounds.path("height").asInt(), marker,
                        saved.path("initialCoronalLevel").asInt(),
                        restoredStatus,
                        restoredStatus == savedStatus
                                ? saved.path("statusDetail").asText()
                                : "Restored from autosave; reopen review when ready");
                BatchSectionProgress progress = v1
                        ? BatchSectionProgress.initial()
                        : mapper.treeToValue(saved.required("progress"),
                                BatchSectionProgress.class);
                progress.requireSourceIdentity(verifiedSource, section);
                if (progress.hasOutputSourceEvidence()) {
                    progress.requireCropPixelIdentity(new ImagePlusSourceImage(source.source()).snapshotRegion(
                            section.minimumX(), section.minimumY(), section.width(), section.height()));
                }
                if (progress.checkpointPath() != null) {
                    final Path checkpoint = file.getParent()
                            .resolve(progress.checkpointPath())
                            .toAbsolutePath().normalize();
                    try {
                        final var store = new ReviewProjectStore();
                        store.header(store.read(checkpoint));
                        progress = progress.reopened(false);
                    } catch (IOException | RuntimeException invalid) {
                        progress = progress.reopened(true);
                        section = section.withStatus(BatchReviewStatus.ERROR,
                                "Saved review is missing or unreadable: "
                                        + checkpoint + ". " + invalid.getMessage());
                    }
                } else {
                    progress = progress.reopened(false);
                }
                final BatchSectionReviewSettings reviewSettings = !v1
                        && saved.hasNonNull("reviewSettings")
                        ? mapper.treeToValue(saved.path("reviewSettings"),
                                BatchSectionReviewSettings.class)
                        : BatchSectionReviewSettings.empty();
                items.add(new BatchReviewItem(source.source(),
                        source.verifiedSource(), section, progress,
                        reviewSettings));
            }

            if (sourceContexts.isEmpty()) {
                throw new IllegalArgumentException(
                        "The batch project contains no verified source records or sections");
            }
            final List<SlideSectionProposal> proposals = new ArrayList<>();
            if (current && root.path("proposals").isArray()) {
                for (final JsonNode savedProposal : root.path("proposals")) {
                    proposals.add(mapper.treeToValue(savedProposal,
                            SlideSectionProposal.class));
                }
            }
            final List<BatchReviewPreset> presets = new ArrayList<>();
            if (!v1 && root.path("presets").isArray()) {
                for (final JsonNode savedPreset : root.path("presets")) {
                    presets.add(mapper.treeToValue(savedPreset,
                            BatchReviewPreset.class));
                }
            }
            final SlideSuggestionRules suggestionRules = current
                    && root.hasNonNull("suggestionRules")
                    ? mapper.treeToValue(root.path("suggestionRules"),
                            SlideSuggestionRules.class)
                    : SlideSuggestionRules.defaults(1);
            final Map<String, SlideSuggestionRules> sourceSuggestionRules =
                    new LinkedHashMap<>();
            if (current && root.path("suggestionRulesBySource").isObject()) {
                final var fields = root.path("suggestionRulesBySource").fields();
                while (fields.hasNext()) {
                    final var field = fields.next();
                    sourceSuggestionRules.put(field.getKey(),
                            mapper.treeToValue(field.getValue(),
                                    SlideSuggestionRules.class));
                }
            }
            final Map<String, MarkerDraft> markerDrafts =
                    loadMarkerDrafts(root, current);
            final int selectedIndex = items.isEmpty() ? -1 : Math.max(0,
                    Math.min(items.size() - 1,
                            root.path("selectedIndex").asInt()));
            final BatchProjectSession project = BatchProjectSession.restore(
                    root.path("projectName").asText(),
                    root.path("createdAt").asText(), file.getParent(),
                    List.copyOf(sourceContexts.values()), items, proposals,
                    presets, suggestionRules, sourceSuggestionRules,
                    markerDrafts, selectedIndex,
                    current && root.hasNonNull("selectedProposalId")
                            ? root.path("selectedProposalId").asText() : null);
            if (!current) project.save();
            return project;
        } catch (final IOException error) {
            throw new IllegalStateException(
                    "Could not read the AtlasAlign batch project", error);
        }
    }

    private static Map<String, MarkerDraft> loadMarkerDrafts(
            final JsonNode root,
            final boolean current) {
        if (!current || !root.has("markerDrafts")) return Map.of();
        final JsonNode savedDrafts = root.path("markerDrafts");
        if (!savedDrafts.isObject()) {
            throw new IllegalArgumentException(
                    "Saved unfinished whole-slide markers are malformed");
        }
        final Map<String, MarkerDraft> drafts = new LinkedHashMap<>();
        final var fields = savedDrafts.fields();
        while (fields.hasNext()) {
            final var field = fields.next();
            final String sourceId = field.getKey();
            final JsonNode saved = field.getValue();
            if (!saved.isObject() || !saved.path("sourceId").isTextual()
                    || !saved.path("sourceId").asText().equals(sourceId)
                    || !saved.path("mode").isTextual()
                    || !saved.path("points").isArray()) {
                throw new IllegalArgumentException(
                        "Saved unfinished marker is missing its source, mode, or points");
            }
            final MarkerDraft.Mode mode;
            try {
                mode = MarkerDraft.Mode.valueOf(saved.path("mode").asText());
            } catch (final IllegalArgumentException invalidMode) {
                throw new IllegalArgumentException(
                        "Saved unfinished marker has an unsupported drawing mode",
                        invalidMode);
            }
            final List<Point2D> points = new ArrayList<>();
            for (final JsonNode point : saved.path("points")) {
                if (!point.isObject() || !point.path("x").isNumber()
                        || !point.path("y").isNumber()) {
                    throw new IllegalArgumentException(
                            "Saved unfinished marker contains a malformed source point");
                }
                points.add(new Point2D(point.path("x").asDouble(),
                        point.path("y").asDouble()));
            }
            drafts.put(sourceId, new MarkerDraft(sourceId, mode, points));
        }
        return Map.copyOf(drafts);
    }

    private static Map<String, BatchSourceContext> loadSourceRecords(
            final JsonNode root,
            final ObjectMapper mapper,
            final List<OpenSource> open) throws IOException {
        final Map<String, BatchSourceContext> result = new LinkedHashMap<>();
        if (!root.path("sourceRecords").isArray()) return result;
        for (final JsonNode saved : root.path("sourceRecords")) {
            final String name = saved.path("sourceName").asText();
            final SourceImageSnapshot snapshot = mapper.treeToValue(
                    saved.path("verifiedSource"), SourceImageSnapshot.class);
            final OpenSource connected = matchingOpenSource(name, snapshot,
                    snapshot.metadata().width(), snapshot.metadata().height(), open);
            final BatchSourceContext source = BatchSourceContext.from(
                    connected.image(), snapshot);
            final String savedId = saved.path("id").asText(source.id());
            if (!savedId.equals(source.id())) {
                throw new IllegalArgumentException(
                        "Saved whole-slide source identity does not match its verified image");
            }
            result.put(source.id(), source);
        }
        return result;
    }

    private static BatchSourceContext resolveSectionSource(
            final String requestedSourceId,
            final String sourceName,
            final SourceImageSnapshot verifiedSource,
            final int sourceWidth,
            final int sourceHeight,
            final Map<String, BatchSourceContext> sourceContexts,
            final List<OpenSource> open) {
        final String stableId = BatchSourceContext.stableId(sourceName,
                verifiedSource);
        final String sourceId = requestedSourceId == null
                || requestedSourceId.isBlank() ? stableId : requestedSourceId;
        final BatchSourceContext existing = sourceContexts.get(sourceId);
        if (existing != null) {
            if (!existing.sourceName().equals(sourceName)
                    || !existing.verifiedSource().equals(verifiedSource)
                    || existing.verifiedSource().metadata().width() != sourceWidth
                    || existing.verifiedSource().metadata().height() != sourceHeight) {
                throw new IllegalArgumentException(
                        "A saved section does not match its whole-slide source record");
            }
            return existing;
        }
        if (!sourceId.equals(stableId)) {
            throw new IllegalArgumentException(
                    "A section refers to an unknown whole-slide source record");
        }
        final OpenSource connected = matchingOpenSource(sourceName,
                verifiedSource, sourceWidth, sourceHeight, open);
        final BatchSourceContext created = BatchSourceContext.from(
                connected.image(), verifiedSource);
        sourceContexts.put(created.id(), created);
        return created;
    }

    private static OpenSource matchingOpenSource(
            final String sourceName,
            final SourceImageSnapshot verifiedSource,
            final int sourceWidth,
            final int sourceHeight,
            final List<OpenSource> open) {
        return open.stream().filter(candidate ->
                Objects.equals(displayName(candidate.image()), sourceName)
                        && candidate.snapshot().equals(verifiedSource)
                        && candidate.snapshot().metadata().width() == sourceWidth
                        && candidate.snapshot().metadata().height() == sourceHeight)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "Open the unchanged source image '" + sourceName
                                + "' before resuming this batch"));
    }

    private static String displayName(final ImagePlus image) {
        final String title = image.getTitle();
        return title == null || title.isBlank() ? "Untitled image" : title;
    }
}
