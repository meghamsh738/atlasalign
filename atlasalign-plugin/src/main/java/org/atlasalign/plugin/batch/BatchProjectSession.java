package org.atlasalign.plugin.batch;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;
import org.atlasalign.core.Point2D;
import org.atlasalign.application.SlideSectionSuggester;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoiSession;

/**
 * Small persistent queue for standalone images or marked whole-slide
 * sections. Pixel data never enters this file; every item is tied to the
 * verified source SHA-256 and original source-coordinate bounds.
 */
public final class BatchProjectSession {

    static final String LEGACY_SCHEMA = "atlasalign-review-batch-v1";
    static final String LEGACY_FILE_NAME = "batch-project.json";
    static final String V2_SCHEMA = "atlasalign-review-batch-v2";
    static final String V2_FILE_NAME = "batch-project-v2.json";
    static final String SCHEMA = "atlasalign-review-batch-v3";
    static final String FILE_NAME = "batch-project-v3.json";

    private final String projectName;
    private final String createdAt;
    private final Path projectDirectory;
    private final ObjectMapper json = new ObjectMapper();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private List<BatchSourceContext> sources;
    private List<BatchReviewItem> items;
    private List<SlideSectionProposal> proposals;
    private List<BatchReviewPreset> presets;
    private SlideSuggestionRules suggestionRules;
    private final Map<String, SlideSuggestionRules> suggestionRulesBySource =
            new LinkedHashMap<>();
    private final Map<String, MarkerDraft> markerDrafts = new LinkedHashMap<>();
    private int selectedIndex;
    private String selectedProposalId;
    private final Deque<EditSnapshot> undo = new ArrayDeque<>();
    private final Deque<EditSnapshot> redo = new ArrayDeque<>();

    private record EditSnapshot(
            List<BatchReviewItem> items,
            List<SlideSectionProposal> proposals,
            int selectedIndex,
            String selectedProposalId) {
    }

    public BatchProjectSession(
            final String projectName,
            final Path projectDirectory,
            final List<BatchReviewItem> items) {
        this(projectName, Instant.now().toString(), projectDirectory,
                sourceContextsFromItems(items), items, List.of(), List.of(),
                SlideSuggestionRules.defaults(1),
                items.isEmpty() ? -1 : 0, null, true);
    }

    /** Creates a slide project with an explicit source even before markers exist. */
    public BatchProjectSession(
            final String projectName,
            final Path projectDirectory,
            final List<BatchReviewItem> items,
            final List<BatchSourceContext> sources) {
        this(projectName, Instant.now().toString(), projectDirectory,
                sources, items, List.of(), List.of(),
                SlideSuggestionRules.defaults(1),
                items.isEmpty() ? -1 : 0, null, true);
    }

    static BatchProjectSession restore(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchReviewItem> items,
            final int selectedIndex) {
        return restore(projectName, createdAt, projectDirectory, items,
                List.of(), selectedIndex);
    }

    static BatchProjectSession restore(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchReviewItem> items,
            final List<BatchReviewPreset> presets,
            final int selectedIndex) {
        return new BatchProjectSession(projectName, createdAt,
                projectDirectory, sourceContextsFromItems(items), items,
                List.of(), presets, SlideSuggestionRules.defaults(1),
                items.isEmpty() ? -1 : selectedIndex, null, false);
    }

    static BatchProjectSession restore(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchSourceContext> sources,
            final List<BatchReviewItem> items,
            final List<SlideSectionProposal> proposals,
            final List<BatchReviewPreset> presets,
            final SlideSuggestionRules suggestionRules,
            final int selectedIndex,
            final String selectedProposalId) {
        return restore(projectName, createdAt, projectDirectory, sources,
                items, proposals, presets, suggestionRules, Map.of(),
                selectedIndex, selectedProposalId);
    }

    static BatchProjectSession restore(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchSourceContext> sources,
            final List<BatchReviewItem> items,
            final List<SlideSectionProposal> proposals,
            final List<BatchReviewPreset> presets,
            final SlideSuggestionRules suggestionRules,
            final Map<String, SlideSuggestionRules> sourceSuggestionRules,
            final int selectedIndex,
            final String selectedProposalId) {
        return restore(projectName, createdAt, projectDirectory, sources,
                items, proposals, presets, suggestionRules,
                sourceSuggestionRules, Map.of(), selectedIndex,
                selectedProposalId);
    }

    static BatchProjectSession restore(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchSourceContext> sources,
            final List<BatchReviewItem> items,
            final List<SlideSectionProposal> proposals,
            final List<BatchReviewPreset> presets,
            final SlideSuggestionRules suggestionRules,
            final Map<String, SlideSuggestionRules> sourceSuggestionRules,
            final Map<String, MarkerDraft> markerDrafts,
            final int selectedIndex,
            final String selectedProposalId) {
        final BatchProjectSession restored = new BatchProjectSession(projectName, createdAt,
                projectDirectory, sources, items, proposals, presets,
                suggestionRules, selectedIndex, selectedProposalId, false);
        restored.restoreSuggestionRulesBySource(sourceSuggestionRules);
        restored.restoreMarkerDrafts(markerDrafts);
        return restored;
    }

    private BatchProjectSession(
            final String projectName,
            final String createdAt,
            final Path projectDirectory,
            final List<BatchSourceContext> sources,
            final List<BatchReviewItem> items,
            final List<SlideSectionProposal> proposals,
            final List<BatchReviewPreset> presets,
            final SlideSuggestionRules suggestionRules,
            final int selectedIndex,
            final String selectedProposalId,
            final boolean saveImmediately) {
        this.projectName = requireText(projectName, "projectName");
        this.projectDirectory = Objects.requireNonNull(
                projectDirectory, "projectDirectory")
                .toAbsolutePath().normalize();
        this.sources = validateSources(sources);
        this.items = List.copyOf(Objects.requireNonNull(items, "items"));
        requireUniqueIdsAndNames(this.items);
        ensureItemsHaveSources(this.items, this.sources);
        this.proposals = validateProposals(proposals, this.sources);
        this.presets = validatePresets(presets);
        this.suggestionRules = Objects.requireNonNull(
                suggestionRules, "suggestionRules");
        for (final BatchSourceContext source : this.sources) {
            suggestionRulesBySource.put(source.id(), this.suggestionRules);
        }
        this.createdAt = requireText(createdAt, "createdAt");
        if (this.items.isEmpty() ? selectedIndex != -1
                : selectedIndex < 0 || selectedIndex >= this.items.size()) {
            throw new IllegalArgumentException(
                    "Saved batch selection is outside the queue");
        }
        this.selectedIndex = selectedIndex;
        if (selectedProposalId != null && this.proposals.stream().noneMatch(
                proposal -> proposal.id().equals(selectedProposalId))) {
            throw new IllegalArgumentException(
                    "Saved proposal selection is outside the pending proposal list");
        }
        this.selectedProposalId = selectedProposalId;
        if (saveImmediately) {
            save();
        }
    }

    synchronized List<BatchReviewItem> items() {
        return items;
    }

    synchronized BatchReviewItem selected() {
        return items.get(selectedIndex);
    }

    synchronized int selectedIndex() {
        return selectedIndex;
    }

    synchronized List<BatchSourceContext> sources() {
        return sources;
    }

    synchronized Optional<BatchSourceContext> source(final String sourceId) {
        return sources.stream().filter(value -> value.id().equals(sourceId))
                .findFirst();
    }

    synchronized Optional<BatchSourceContext> primarySource() {
        return sources.stream().findFirst();
    }

    synchronized Map<String, MarkerDraft> markerDrafts() {
        return Map.copyOf(markerDrafts);
    }

    synchronized Optional<MarkerDraft> markerDraft(final String sourceId) {
        return Optional.ofNullable(markerDrafts.get(
                requireText(sourceId, "sourceId")));
    }

    /**
     * Saves or explicitly clears an unfinished source marker. Drafts are not
     * accepted sections and do not participate in marker-edit undo history.
     */
    synchronized void setMarkerDraft(
            final String sourceId,
            final MarkerDraft draft) {
        final String checkedId = requireText(sourceId, "sourceId");
        final BatchSourceContext context = source(checkedId).orElseThrow(() ->
                new IllegalArgumentException(
                        "An unfinished marker refers to an unknown whole-slide source"));
        if (draft == null) {
            final MarkerDraft previous = markerDrafts.remove(checkedId);
            if (previous != null) {
                try {
                    save();
                } catch (final RuntimeException failure) {
                    markerDrafts.put(checkedId, previous);
                    throw failure;
                }
            }
            return;
        }
        if (!draft.sourceId().equals(checkedId)) {
            throw new IllegalArgumentException(
                    "An unfinished marker source identity does not match its source key");
        }
        draft.validateWithin(context.verifiedSource().metadata().width(),
                context.verifiedSource().metadata().height());
        if (draft.equals(markerDrafts.get(checkedId))) return;
        final MarkerDraft previous = markerDrafts.put(checkedId, draft);
        try {
            save();
        } catch (final RuntimeException failure) {
            if (previous == null) markerDrafts.remove(checkedId);
            else markerDrafts.put(checkedId, previous);
            throw failure;
        }
    }

    synchronized List<SlideSectionProposal> proposals() {
        return proposals;
    }

    synchronized Optional<SlideSectionProposal> selectedProposal() {
        if (selectedProposalId == null) return Optional.empty();
        return proposals.stream().filter(value -> value.id()
                .equals(selectedProposalId)).findFirst();
    }

    synchronized SlideSuggestionRules suggestionRules() {
        return suggestionRules;
    }

    synchronized SlideSuggestionRules suggestionRules(final String sourceId) {
        return suggestionRulesBySource.getOrDefault(sourceId, suggestionRules);
    }

    synchronized boolean canUndo() {
        return !undo.isEmpty();
    }

    synchronized boolean canRedo() {
        return !redo.isEmpty();
    }

    synchronized void selectProposal(final String proposalId) {
        final String checked = requireText(proposalId, "proposalId");
        if (proposals.stream().noneMatch(value -> value.id().equals(checked))) {
            throw new IllegalArgumentException("Unknown slide section proposal");
        }
        if (checked.equals(selectedProposalId)) return;
        selectedProposalId = checked;
        save();
        notifyListeners();
    }

    public synchronized void setSuggestionRules(final SlideSuggestionRules rules) {
        final SlideSuggestionRules checked = Objects.requireNonNull(rules, "rules");
        if (sources.stream().anyMatch(source -> checked.channel()
                > source.source().getNChannels())) {
            throw new IllegalArgumentException(
                    "Suggestion channel is outside a whole-slide source");
        }
        suggestionRules = checked;
        for (final BatchSourceContext source : sources) {
            suggestionRulesBySource.put(source.id(), suggestionRules);
        }
        save();
        notifyListeners();
    }

    public synchronized void setSuggestionRules(
            final String sourceId,
            final SlideSuggestionRules rules) {
        final BatchSourceContext source = source(sourceId).orElseThrow(() ->
                new IllegalArgumentException("Unknown whole-slide source"));
        final SlideSuggestionRules checked = Objects.requireNonNull(rules, "rules");
        if (checked.channel() > source.source().getNChannels()) {
            throw new IllegalArgumentException(
                    "Suggestion channel is outside the whole-slide source");
        }
        suggestionRulesBySource.put(sourceId, checked);
        save();
        notifyListeners();
    }

    private synchronized void restoreSuggestionRulesBySource(
            final Map<String, SlideSuggestionRules> values) {
        for (final Map.Entry<String, SlideSuggestionRules> entry
                : Objects.requireNonNull(values, "values").entrySet()) {
            final BatchSourceContext source = source(entry.getKey()).orElseThrow(() ->
                    new IllegalArgumentException(
                            "Suggestion settings refer to an unknown whole-slide source"));
            final SlideSuggestionRules rules = Objects.requireNonNull(
                    entry.getValue(), "source suggestion rules");
            if (rules.channel() > source.source().getNChannels()) {
                throw new IllegalArgumentException(
                        "Saved suggestion channel is outside the whole-slide source");
            }
            suggestionRulesBySource.put(entry.getKey(), rules);
        }
    }

    private synchronized void restoreMarkerDrafts(
            final Map<String, MarkerDraft> values) {
        final Map<String, MarkerDraft> checked = new LinkedHashMap<>();
        for (final Map.Entry<String, MarkerDraft> entry
                : Objects.requireNonNull(values, "markerDrafts").entrySet()) {
            final String sourceId = requireText(entry.getKey(), "sourceId");
            final MarkerDraft draft = Objects.requireNonNull(
                    entry.getValue(), "markerDraft");
            if (!sourceId.equals(draft.sourceId())) {
                throw new IllegalArgumentException(
                        "An unfinished marker source identity does not match its source key");
            }
            final BatchSourceContext context = source(sourceId).orElseThrow(() ->
                    new IllegalArgumentException(
                            "An unfinished marker refers to an unknown whole-slide source"));
            draft.validateWithin(context.verifiedSource().metadata().width(),
                    context.verifiedSource().metadata().height());
            checked.put(sourceId, draft);
        }
        markerDrafts.putAll(checked);
    }

    synchronized void select(final int index) {
        if (index < 0 || index >= items.size()) {
            throw new IllegalArgumentException(
                    "Batch selection is outside the queue");
        }
        if (selectedIndex == index && selectedProposalId == null) return;
        selectedIndex = index;
        selectedProposalId = null;
        save();
        notifyListeners();
    }

    synchronized SlideSectionProposal addManualProposal(
            final String sourceId,
            final String requestedName,
            final List<Point2D> sourceVertices,
            final String replacementOfSectionId) {
        return addProposal(sourceId, requestedName, sourceVertices,
                SlideSectionProposal.Origin.MANUAL, -1, 0, 0, 0, 0,
                replacementOfSectionId, true);
    }

    synchronized void replaceAutomaticSuggestions(
            final String sourceId,
            final org.atlasalign.application.SlideSectionSuggester.Result result,
            final String expectedSourceSha256) {
        final BatchSourceContext source = source(sourceId).orElseThrow(() ->
                new IllegalArgumentException("Unknown whole-slide source"));
        if (!source.verifiedSource().pixelSha256().equals(expectedSourceSha256)
                || result == null) {
            throw new IllegalStateException(
                    "The whole-slide source changed while suggestions were being calculated");
        }
        final var checkedResult = Objects.requireNonNull(result, "result");
        if (checkedResult.sourceWidth()
                        != source.verifiedSource().metadata().width()
                || checkedResult.sourceHeight()
                        != source.verifiedSource().metadata().height()) {
            throw new IllegalArgumentException(
                    "Slide-suggestion geometry does not match its verified source dimensions");
        }
        final String priorSelection = selectedProposalId;
        recordUndo();
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        updated.removeIf(proposal -> proposal.sourceId().equals(sourceId)
                && proposal.origin() == SlideSectionProposal.Origin.AUTOMATIC);
        int ordinal = 1;
        for (final var suggestion : checkedResult.suggestions()) {
            final String name = uniqueProposalName("Proposal " + ordinal++, updated, null);
            updated.add(new SlideSectionProposal("proposal-" + UUID.randomUUID(),
                    sourceId, name, suggestion.sourceBounds(),
                    SlideSectionProposal.Origin.AUTOMATIC,
                    checkedResult.threshold(), checkedResult.previewWidth(),
                    checkedResult.previewHeight(),
                    suggestion.previewComponentPixels(),
                    suggestion.approximateSourceArea(), null));
        }
        proposals = validateProposals(updated, sources);
        selectedProposalId = proposals.stream()
                .filter(proposal -> proposal.id().equals(priorSelection))
                .map(SlideSectionProposal::id).findFirst()
                .orElseGet(() -> proposals.stream()
                        .filter(proposal -> proposal.sourceId().equals(sourceId)
                                && proposal.origin() == SlideSectionProposal.Origin.AUTOMATIC)
                        .map(SlideSectionProposal::id).findFirst().orElse(null));
        save();
        notifyListeners();
    }

    synchronized void editProposal(
            final String proposalId,
            final List<Point2D> vertices) {
        final int index = proposalIndex(proposalId);
        final SlideSectionProposal proposal = proposals.get(index);
        final BatchSourceContext source = source(proposal.sourceId()).orElseThrow();
        final List<Point2D> checked = BatchMarkerGeometry.checked(vertices,
                source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height());
        if (proposal.markerVertices().equals(checked)) return;
        recordUndo();
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        updated.set(index, proposal.withVertices(checked));
        proposals = List.copyOf(updated);
        selectedProposalId = proposal.id();
        save();
        notifyListeners();
    }

    synchronized List<SlideSectionProposal> splitProposal(
            final String proposalId,
            final List<List<Point2D>> parts) {
        final int index = proposalIndex(proposalId);
        final SlideSectionProposal original = proposals.get(index);
        final BatchSourceContext source = source(original.sourceId()).orElseThrow();
        final List<List<Point2D>> checkedParts = checkedSplitParts(parts,
                source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height());
        recordUndo();
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        updated.remove(index);
        final List<SlideSectionProposal> created = new ArrayList<>();
        for (int part = 0; part < checkedParts.size(); part++) {
            final String name = uniqueProposalName(original.name() + " part "
                    + (part + 1), updated, null);
            final SlideSectionProposal proposal = new SlideSectionProposal(
                    "proposal-" + UUID.randomUUID(), original.sourceId(), name,
                    checkedParts.get(part), SlideSectionProposal.Origin.SPLIT,
                    -1, 0, 0, 0, 0,
                    original.replacementOfSectionId());
            updated.add(proposal);
            created.add(proposal);
        }
        proposals = validateProposals(updated, sources);
        selectedProposalId = created.get(0).id();
        save();
        notifyListeners();
        return List.copyOf(created);
    }

    synchronized List<SlideSectionProposal> splitAcceptedSection(
            final String sectionId,
            final List<List<Point2D>> parts) {
        final BatchReviewItem original = items.get(indexOf(sectionId));
        final String sourceId = BatchSourceContext.stableId(
                original.section().sourceName(), original.verifiedSource());
        final BatchSourceContext source = source(sourceId).orElseThrow();
        final List<List<Point2D>> checkedParts = checkedSplitParts(parts,
                source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height());
        recordUndo();
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        final List<SlideSectionProposal> created = new ArrayList<>();
        for (int part = 0; part < checkedParts.size(); part++) {
            final String name = uniqueProposalName(original.section().name()
                    + " part " + (part + 1), updated, null);
            final SlideSectionProposal proposal = new SlideSectionProposal(
                    "proposal-" + UUID.randomUUID(), sourceId, name,
                    checkedParts.get(part), SlideSectionProposal.Origin.SPLIT,
                    -1, 0, 0, 0, 0, original.section().id());
            updated.add(proposal);
            created.add(proposal);
        }
        proposals = validateProposals(updated, sources);
        selectedProposalId = created.get(0).id();
        save();
        notifyListeners();
        return List.copyOf(created);
    }

    synchronized void removeProposal(final String proposalId) {
        final int index = proposalIndex(proposalId);
        recordUndo();
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        updated.remove(index);
        proposals = List.copyOf(updated);
        if (Objects.equals(selectedProposalId, proposalId)) {
            selectedProposalId = updated.isEmpty() ? null
                    : updated.get(Math.min(index, updated.size() - 1)).id();
        }
        save();
        notifyListeners();
    }

    synchronized BatchReviewItem acceptProposal(
            final String proposalId,
            final int coronalLevel) {
        if (coronalLevel < 0 || coronalLevel > 527) {
            throw new IllegalArgumentException(
                    "Allen coronal level must be in 0..527");
        }
        final int proposalIndex = proposalIndex(proposalId);
        final SlideSectionProposal proposal = proposals.get(proposalIndex);
        final BatchSourceContext source = source(proposal.sourceId()).orElseThrow();
        final List<Point2D> vertices = BatchMarkerGeometry.checked(
                proposal.markerVertices(), source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height());
        final BatchReviewItem original = proposal.replacementOfSectionId() == null
                ? null : items.get(indexOf(proposal.replacementOfSectionId()));
        if (original != null && (original.source() != source.source()
                || !original.verifiedSource().equals(source.verifiedSource()))) {
            throw new IllegalArgumentException(
                    "A replacement marker must retain its original source identity");
        }
        recordUndo();
        final BatchMarkerGeometry.Bounds bounds = BatchMarkerGeometry.bounds(vertices);
        final String sectionId = "section-" + UUID.randomUUID();
        final String sectionName = uniqueName(proposal.name(), null);
        final BatchSection section = new BatchSection(sectionId, sectionName,
                source.sourceName(), source.verifiedSource().pixelSha256(),
                source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height(), bounds.x(),
                bounds.y(), bounds.width(), bounds.height(), vertices,
                coronalLevel, BatchReviewStatus.PENDING, "");
        final BatchSectionReviewSettings reviewSettings = original == null
                ? BatchSectionReviewSettings.empty()
                : original.reviewSettings().asReplacementOf(
                        original.section().id());
        final BatchReviewItem accepted = new BatchReviewItem(source.source(),
                source.verifiedSource(), section, BatchSectionProgress.initial(),
                reviewSettings);
        final List<BatchReviewItem> updatedItems = new ArrayList<>(items);
        updatedItems.add(accepted);
        items = List.copyOf(updatedItems);
        final List<SlideSectionProposal> updatedProposals = new ArrayList<>(proposals);
        updatedProposals.remove(proposalIndex);
        proposals = List.copyOf(updatedProposals);
        selectedIndex = items.size() - 1;
        selectedProposalId = null;
        save();
        notifyListeners();
        return accepted;
    }

    synchronized void removeUnstartedSection(final String sectionId) {
        final int index = indexOf(sectionId);
        final BatchReviewItem item = items.get(index);
        if (item.section().status() != BatchReviewStatus.PENDING
                || item.progress().checkpointPath() != null
                || item.progress().roiRevision() >= 0) {
            throw new IllegalStateException(
                    "This section has review progress or a checkpoint; keep it and create a replacement if its bounds need changing");
        }
        recordUndo();
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        updated.remove(index);
        items = List.copyOf(updated);
        selectedIndex = updated.isEmpty() ? -1
                : Math.min(index, updated.size() - 1);
        selectedProposalId = null;
        save();
        notifyListeners();
    }

    synchronized void undoMarkerEdit() {
        if (undo.isEmpty()) return;
        redo.push(snapshot());
        restoreSnapshot(undo.pop());
        save();
        notifyListeners();
    }

    synchronized void redoMarkerEdit() {
        if (redo.isEmpty()) return;
        undo.push(snapshot());
        restoreSnapshot(redo.pop());
        save();
        notifyListeners();
    }

    synchronized Optional<Integer> nextPendingIndex() {
        if (items.isEmpty()) return Optional.empty();
        for (int offset = 1; offset <= items.size(); offset++) {
            final int index = (selectedIndex + offset) % items.size();
            if (items.get(index).section().status()
                    == BatchReviewStatus.PENDING
                    || items.get(index).section().status()
                    == BatchReviewStatus.ERROR) {
                return Optional.of(index);
            }
        }
        return Optional.empty();
    }

    synchronized void renameSelected(final String name) {
        final String checked = uniqueName(requireText(name, "name"),
                selected().section().id());
        replaceSelected(selected().section().withName(checked));
        replaceProgress(selectedIndex, selected().progress().withBatchSourceName(checked + ".tif"));
    }

    synchronized void setSelectedCoronalLevel(final int level) {
        replaceSelected(selected().section()
                .withInitialCoronalLevel(level));
    }

    /** Adds a marked source-space polygon as its own independently checkpointed section. */
    synchronized BatchReviewItem addMarkerFromSection(
            final String sourceSectionId,
            final String requestedName,
            final List<Point2D> sourceVertices,
            final int coronalLevel,
            final String replacementOfSectionId) {
        final BatchReviewItem sourceItem = items.get(indexOf(sourceSectionId));
        if (replacementOfSectionId != null) {
            final BatchReviewItem original = items.get(indexOf(replacementOfSectionId));
            if (original.source() != sourceItem.source()
                    || !original.verifiedSource().equals(sourceItem.verifiedSource())) {
                throw new IllegalArgumentException(
                        "A replacement marker must retain its original source identity");
            }
        }
        final List<Point2D> vertices = checkedMarkerVertices(
                sourceVertices, sourceItem.section().sourceWidth(),
                sourceItem.section().sourceHeight());
        final int minimumX = Math.max(0, (int) Math.floor(vertices.stream()
                .mapToDouble(Point2D::x).min().orElseThrow()));
        final int minimumY = Math.max(0, (int) Math.floor(vertices.stream()
                .mapToDouble(Point2D::y).min().orElseThrow()));
        final int maximumX = Math.min(sourceItem.section().sourceWidth(),
                (int) Math.ceil(vertices.stream().mapToDouble(Point2D::x)
                        .max().orElseThrow()));
        final int maximumY = Math.min(sourceItem.section().sourceHeight(),
                (int) Math.ceil(vertices.stream().mapToDouble(Point2D::y)
                        .max().orElseThrow()));
        if (maximumX - minimumX < 2 || maximumY - minimumY < 2) {
            throw new IllegalArgumentException(
                    "A section marker must enclose at least a 2 by 2 source-pixel area");
        }
        final String id = "section-" + UUID.randomUUID();
        final String name = uniqueName(requireText(requestedName, "name"), null);
        final BatchSection section = new BatchSection(id, name,
                sourceItem.section().sourceName(),
                sourceItem.section().sourcePixelSha256(),
                sourceItem.section().sourceWidth(),
                sourceItem.section().sourceHeight(), minimumX, minimumY,
                maximumX - minimumX, maximumY - minimumY, vertices,
                coronalLevel, BatchReviewStatus.PENDING, "");
        // Reuse only image-scope and target metadata. The replacement gets a
        // fresh progress/checkpoint and never receives the original ROI geometry.
        final BatchReviewItem settingsBasis = replacementOfSectionId == null
                ? sourceItem : items.get(indexOf(replacementOfSectionId));
        BatchSectionReviewSettings reviewSettings = settingsBasis.reviewSettings();
        if (replacementOfSectionId != null) {
            reviewSettings = reviewSettings.asReplacementOf(replacementOfSectionId);
        }
        final BatchReviewItem replacement = new BatchReviewItem(
                sourceItem.source(), sourceItem.verifiedSource(), section,
                BatchSectionProgress.initial(), reviewSettings);
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        updated.add(replacement);
        items = List.copyOf(updated);
        selectedIndex = updated.size() - 1;
        save();
        notifyListeners();
        return replacement;
    }

    synchronized List<BatchReviewPreset> presets() {
        return presets;
    }

    synchronized Optional<BatchReviewPreset> preset(final String name) {
        return presets.stream().filter(value -> value.name()
                .equalsIgnoreCase(name)).findFirst();
    }

    synchronized void savePreset(final BatchReviewPreset preset) {
        final BatchReviewPreset checked = Objects.requireNonNull(preset, "preset");
        final List<BatchReviewPreset> updated = new ArrayList<>(presets);
        final int existing = presetIndex(checked.name());
        if (existing >= 0) {
            updated.set(existing, checked);
        } else {
            updated.add(checked);
        }
        presets = validatePresets(updated);
        save();
        notifyListeners();
    }

    /** Applies only to selected, compatible, unstarted sections; all exceptions are persisted. */
    synchronized PresetApplicationResult applyPresetToSections(
            final String presetName,
            final Set<String> sectionIds,
            final Set<String> protectedSectionIds) {
        final BatchReviewPreset selectedPreset = preset(presetName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown batch preset"));
        if (sectionIds == null || sectionIds.isEmpty()) {
            throw new IllegalArgumentException("Select at least one section");
        }
        final Set<String> selected = Set.copyOf(sectionIds);
        final Set<String> protectedIds = protectedSectionIds == null
                ? Set.of() : Set.copyOf(protectedSectionIds);
        selected.forEach(this::indexOf);
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        final List<String> applied = new ArrayList<>();
        final Map<String, String> exceptions = new LinkedHashMap<>();
        for (int index = 0; index < updated.size(); index++) {
            final BatchReviewItem item = updated.get(index);
            final String id = item.section().id();
            if (!selected.contains(id)) {
                continue;
            }
            String exception = null;
            if (item.section().status() != BatchReviewStatus.PENDING
                    || protectedIds.contains(id)
                    || item.progress().checkpointPath() != null
                    || item.progress().roiRevision() >= 0) {
                exception = "Existing review, checkpoint, ROI draft, or non-pending section state retained; create a replacement section to apply this preset.";
            } else {
                try {
                    selectedPreset.validateAgainst(item.verifiedSource().metadata());
                } catch (final IllegalArgumentException incompatible) {
                    exception = incompatible.getMessage();
                }
            }
            if (exception == null) {
                updated.set(index, item.withReviewSettings(
                        item.reviewSettings().withPreset(selectedPreset)));
                applied.add(id);
            } else {
                updated.set(index, item.withReviewSettings(
                        item.reviewSettings().withException(
                                selectedPreset.name() + ": " + exception)));
                exceptions.put(id, exception);
            }
        }
        if (!updated.equals(items)) {
            items = List.copyOf(updated);
            save();
            notifyListeners();
        }
        return new PresetApplicationResult(applied, exceptions);
    }

    record PresetApplicationResult(List<String> appliedSectionIds,
            Map<String, String> exceptions) {
        PresetApplicationResult {
            appliedSectionIds = List.copyOf(appliedSectionIds);
            exceptions = Map.copyOf(exceptions);
        }
    }

    synchronized void setStatus(
            final String sectionId,
            final BatchReviewStatus status,
            final String detail) {
        final int index = indexOf(sectionId);
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        updated.set(index, updated.get(index).withSection(
                updated.get(index).section().withStatus(status, detail)));
        items = List.copyOf(updated);
        save();
        notifyListeners();
    }

    synchronized void moveSelected(final int delta) {
        if (selectedProposalId != null || items.isEmpty()) return;
        final int target = selectedIndex + delta;
        if (target < 0 || target >= items.size()) {
            return;
        }
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        recordUndo();
        final BatchReviewItem item = updated.remove(selectedIndex);
        updated.add(target, item);
        items = List.copyOf(updated);
        selectedIndex = target;
        save();
        notifyListeners();
    }

    Path projectDirectory() {
        return projectDirectory;
    }

    public Path projectFile() {
        return projectDirectory.resolve(FILE_NAME);
    }

    Path defaultCheckpoint(final BatchSection section) {
        return projectDirectory.resolve("sections").resolve(section.id()).resolve("review.atlasalign.json");
    }

    Optional<Path> checkpoint(final BatchReviewItem item) {
        return Optional.ofNullable(item.progress().checkpointPath())
                .map(value -> projectDirectory.resolve(value).toAbsolutePath().normalize());
    }

    synchronized void reviewProgress(final String sectionId, final long revision, final boolean accepted,
            final ReviewerRoiSession.Snapshot rois, final ExportSelection selection,
            final Path checkpoint, final String saveState) {
        reviewProgress(sectionId, revision, accepted, rois, selection, checkpoint, saveState, null);
    }

    synchronized void reviewProgress(final String sectionId, final long revision, final boolean accepted,
            final ReviewerRoiSession.Snapshot rois, final ExportSelection selection,
            final Path checkpoint, final String saveState,
            final org.atlasalign.plugin.export.ManualRoiExportIdentity identity) {
        final int index = indexOf(sectionId);
        final BatchReviewItem item = items.get(index);
        if (!rois.sectionId().equals(sectionId) || rois.sourceWidth() != item.section().width()
                || rois.sourceHeight() != item.section().height()) throw new IllegalArgumentException("Review progress belongs to another section");
        selection.validateAgainst(item.verifiedSource().metadata());
        final var next = item.progress().review(revision, accepted, rois, selection,
                checkpoint == null ? null : BatchSectionProgress.reference(projectDirectory, checkpoint),
                BatchSectionProgress.SaveState.valueOf(saveState)).withManualOutputIdentity(identity)
                .withBatchSourceName(item.section().name() + ".tif");
        replaceProgress(index, next);
    }

    synchronized void exported(final String sectionId, final Path directory) {
        final var progress = items.get(indexOf(sectionId)).progress();
        if (progress.exportSelection() == null || progress.roiContentSha256().isEmpty()) {
            throw new IllegalStateException("Record the exported review and ROI scope before marking export progress");
        }
        replaceProgress(indexOf(sectionId), progress.withExport(new BatchSectionProgress.ExportStamp(
                progress.alignmentRevision(), progress.roiContentSha256(), progress.exportSelection(),
                directory.toAbsolutePath().normalize().toString(), progress.manualOutputIdentity())));
    }

    synchronized void exportedSnapshot(final String sectionId, final long revision,
            final ReviewerRoiSession.Snapshot rois, final ExportSelection selection, final Path directory) {
        exportedSnapshot(sectionId, revision, rois, selection, directory, null);
    }

    synchronized void exportedSnapshot(final String sectionId, final long revision,
            final ReviewerRoiSession.Snapshot rois, final ExportSelection selection, final Path directory,
            final org.atlasalign.plugin.export.ManualRoiExportIdentity identity) {
        exportedSnapshot(sectionId, revision, rois, selection, directory, identity, false);
    }

    synchronized void exportedSnapshot(final String sectionId, final long revision,
            final ReviewerRoiSession.Snapshot rois, final ExportSelection selection, final Path directory,
            final org.atlasalign.plugin.export.ManualRoiExportIdentity identity, final boolean fixedBatchUnion) {
        final int index = indexOf(sectionId);
        var current = items.get(index).progress();
        // Legacy drafts can be exported before the first full review. Record that known ROI state only.
        if (current.roiRevision() < 0) current = current.withSnapshot(revision, false, rois, selection,
                current.checkpointPath(), current.saveState()).withManualOutputIdentity(identity);
        if (current.manualOutputIdentity() == null && identity != null
                && current.roiContentSha256().equals(identity.roiContentSha256())
                && selection.equals(current.exportSelection())) {
            current = current.withManualOutputIdentity(identity);
        }
        current = current.withBatchSourceName(items.get(index).section().name() + ".tif");
        replaceProgress(index, current.withExport(new BatchSectionProgress.ExportStamp(revision,
                BatchSectionProgress.roiHash(rois), selection, directory.toAbsolutePath().normalize().toString(), identity, fixedBatchUnion)));
    }

    private void replaceProgress(final int index, final BatchSectionProgress progress) {
        if (items.get(index).progress().equals(progress)) return;
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        updated.set(index, updated.get(index).withProgress(progress));
        items = List.copyOf(updated);
        save(); notifyListeners();
    }

    void addListener(final Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public synchronized void save() {
        try {
            Files.createDirectories(projectDirectory);
            final Path target = projectFile();
            final Path temporary = projectDirectory.resolve(
                    FILE_NAME + ".tmp");
            json.writerWithDefaultPrettyPrinter().writeValue(
                    temporary.toFile(), document());
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (final IOException error) {
            throw new IllegalStateException(
                    "Could not save the AtlasAlign batch project", error);
        }
    }

    private Map<String, Object> document() {
        final Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", SCHEMA);
        root.put("projectName", projectName);
        root.put("createdAt", createdAt);
        root.put("updatedAt", Instant.now().toString());
        root.put("selectedIndex", selectedIndex);
        root.put("selectedProposalId", selectedProposalId);
        root.put("sourceRecords", sources.stream().map(value -> Map.of(
                "id", value.id(),
                "sourceName", value.sourceName(),
                "verifiedSource", value.verifiedSource())).toList());
        root.put("suggestionRules", suggestionRules);
        root.put("suggestionRulesBySource", suggestionRulesBySource);
        root.put("markerDrafts", markerDrafts);
        root.put("proposals", proposals);
        root.put("presets", presets);
        final List<Map<String, Object>> sections = new ArrayList<>();
        for (int order = 0; order < items.size(); order++) {
            final BatchReviewItem item = items.get(order);
            final BatchSection section = item.section();
            final Map<String, Object> value = new LinkedHashMap<>();
            value.put("order", order + 1);
            value.put("id", section.id());
            value.put("name", section.name());
            value.put("sourceName", section.sourceName());
            value.put("sourceId", BatchSourceContext.stableId(
                    section.sourceName(), item.verifiedSource()));
            value.put("sourcePixelSha256", section.sourcePixelSha256());
            value.put("sourceWidth", section.sourceWidth());
            value.put("sourceHeight", section.sourceHeight());
            value.put("verifiedSource", item.verifiedSource());
            value.put("bounds", Map.of(
                    "minimumX", section.minimumX(),
                    "minimumY", section.minimumY(),
                    "width", section.width(),
                    "height", section.height()));
            value.put("markerVertices", section.markerVertices().stream()
                    .map(point -> Map.of("x", point.x(), "y", point.y()))
                    .toList());
            value.put("initialCoronalLevel",
                    section.initialCoronalLevel());
            value.put("status", section.status().name());
            value.put("statusDetail", section.statusDetail());
            value.put("progress", item.progress());
            value.put("reviewSettings", item.reviewSettings());
            sections.add(value);
        }
        root.put("sections", sections);
        return root;
    }

    private void replaceSelected(final BatchSection section) {
        final List<BatchReviewItem> updated = new ArrayList<>(items);
        updated.set(selectedIndex,
                updated.get(selectedIndex).withSection(section));
        items = List.copyOf(updated);
        save();
        notifyListeners();
    }

    private SlideSectionProposal addProposal(
            final String sourceId,
            final String requestedName,
            final List<Point2D> sourceVertices,
            final SlideSectionProposal.Origin origin,
            final int threshold,
            final int previewWidth,
            final int previewHeight,
            final int componentPixels,
            final double approximateSourceArea,
            final String replacementOfSectionId,
            final boolean recordHistory) {
        final BatchSourceContext source = source(sourceId).orElseThrow(() ->
                new IllegalArgumentException("Unknown whole-slide source"));
        final List<Point2D> vertices = BatchMarkerGeometry.checked(
                sourceVertices, source.verifiedSource().metadata().width(),
                source.verifiedSource().metadata().height());
        if (replacementOfSectionId != null) {
            final BatchReviewItem original = items.get(indexOf(
                    replacementOfSectionId));
            if (original.source() != source.source()
                    || !original.verifiedSource().equals(source.verifiedSource())) {
                throw new IllegalArgumentException(
                        "A replacement marker must retain its original source identity");
            }
        }
        if (recordHistory) recordUndo();
        final String name = uniqueProposalName(requestedName, proposals, null);
        final SlideSectionProposal proposal = new SlideSectionProposal(
                "proposal-" + UUID.randomUUID(), sourceId, name, vertices,
                origin, threshold, previewWidth, previewHeight,
                componentPixels, approximateSourceArea,
                replacementOfSectionId);
        final List<SlideSectionProposal> updated = new ArrayList<>(proposals);
        updated.add(proposal);
        proposals = validateProposals(updated, sources);
        selectedProposalId = proposal.id();
        save();
        notifyListeners();
        return proposal;
    }

    private static List<List<Point2D>> checkedSplitParts(
            final List<List<Point2D>> parts,
            final int sourceWidth,
            final int sourceHeight) {
        if (parts == null || parts.size() != 2) {
            throw new IllegalArgumentException(
                    "A split preview must contain exactly two section markers");
        }
        return parts.stream().map(vertices -> BatchMarkerGeometry.checked(
                vertices, sourceWidth, sourceHeight)).toList();
    }

    private void recordUndo() {
        undo.push(snapshot());
        redo.clear();
    }

    private EditSnapshot snapshot() {
        return new EditSnapshot(items, proposals, selectedIndex,
                selectedProposalId);
    }

    private void restoreSnapshot(final EditSnapshot snapshot) {
        items = snapshot.items();
        proposals = snapshot.proposals();
        selectedIndex = snapshot.selectedIndex();
        selectedProposalId = snapshot.selectedProposalId();
    }

    private int proposalIndex(final String proposalId) {
        for (int index = 0; index < proposals.size(); index++) {
            if (proposals.get(index).id().equals(proposalId)) return index;
        }
        throw new IllegalArgumentException("Unknown slide section proposal");
    }

    private String uniqueProposalName(
            final String requested,
            final List<SlideSectionProposal> existing,
            final String excludedId) {
        String candidate = requireText(requested, "name");
        int suffix = 2;
        while (proposalNameExists(candidate, existing, excludedId)
                || nameExists(candidate, null)) {
            candidate = requested.trim() + " " + suffix++;
        }
        return candidate;
    }

    private static boolean proposalNameExists(
            final String candidate,
            final List<SlideSectionProposal> existing,
            final String excludedId) {
        return existing.stream().anyMatch(proposal ->
                !proposal.id().equals(excludedId)
                        && proposal.name().equalsIgnoreCase(candidate));
    }

    private static List<BatchSourceContext> sourceContextsFromItems(
            final List<BatchReviewItem> items) {
        final List<BatchReviewItem> checked = List.copyOf(
                Objects.requireNonNull(items, "items"));
        final Map<String, BatchSourceContext> contexts = new LinkedHashMap<>();
        for (final BatchReviewItem item : checked) {
            final BatchSourceContext source = BatchSourceContext.from(
                    item.source(), item.verifiedSource());
            contexts.putIfAbsent(source.id(), source);
        }
        return List.copyOf(contexts.values());
    }

    private static List<BatchSourceContext> validateSources(
            final List<BatchSourceContext> values) {
        final List<BatchSourceContext> checked = List.copyOf(
                Objects.requireNonNull(values, "sources"));
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(
                    "A batch project needs an explicit verified source context");
        }
        final Set<String> ids = new java.util.HashSet<>();
        for (final BatchSourceContext source : checked) {
            Objects.requireNonNull(source, "source");
            if (!ids.add(source.id())) {
                throw new IllegalArgumentException(
                        "Batch source identifiers must be unique");
            }
        }
        return checked;
    }

    private static void ensureItemsHaveSources(
            final List<BatchReviewItem> items,
            final List<BatchSourceContext> sources) {
        for (final BatchReviewItem item : items) {
            final String id = BatchSourceContext.stableId(
                    item.section().sourceName(), item.verifiedSource());
            final BatchSourceContext source = sources.stream()
                    .filter(value -> value.id().equals(id))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException(
                            "A queued section has no matching source record"));
            if (source.source() != item.source()
                    || !source.verifiedSource().equals(item.verifiedSource())) {
                throw new IllegalArgumentException(
                        "A queued section and its source record disagree");
            }
        }
    }

    private static List<SlideSectionProposal> validateProposals(
            final List<SlideSectionProposal> values,
            final List<BatchSourceContext> sources) {
        final List<SlideSectionProposal> checked = List.copyOf(
                Objects.requireNonNull(values, "proposals"));
        final Set<String> ids = new java.util.HashSet<>();
        final Set<String> names = new java.util.HashSet<>();
        for (final SlideSectionProposal proposal : checked) {
            Objects.requireNonNull(proposal, "proposal");
            if (!ids.add(proposal.id()) || !names.add(
                    proposal.name().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Pending proposal identifiers and names must be unique");
            }
            final BatchSourceContext source = sources.stream()
                    .filter(value -> value.id().equals(proposal.sourceId()))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException(
                            "A proposal refers to an unknown source record"));
            BatchMarkerGeometry.checked(proposal.markerVertices(),
                    source.verifiedSource().metadata().width(),
                    source.verifiedSource().metadata().height());
        }
        return checked;
    }

    private int indexOf(final String sectionId) {
        for (int index = 0; index < items.size(); index++) {
            if (items.get(index).section().id().equals(sectionId)) {
                return index;
            }
        }
        throw new IllegalArgumentException("Unknown batch section");
    }

    synchronized int indexOfSectionId(final String sectionId) {
        return indexOf(sectionId);
    }

    private int presetIndex(final String name) {
        for (int index = 0; index < presets.size(); index++) {
            if (presets.get(index).name().equalsIgnoreCase(name)) {
                return index;
            }
        }
        return -1;
    }

    private String uniqueName(
            final String requested,
            final String excludedId) {
        String candidate = requested;
        int suffix = 2;
        while (nameExists(candidate, excludedId)) {
            candidate = requested + " " + suffix++;
        }
        return candidate;
    }

    private boolean nameExists(
            final String candidate,
            final String excludedId) {
        return items.stream().map(BatchReviewItem::section)
                .anyMatch(section -> !section.id().equals(excludedId)
                        && section.name().equalsIgnoreCase(candidate));
    }

    private void notifyListeners() {
        listeners.forEach(Runnable::run);
    }

    private static void requireUniqueIdsAndNames(
            final List<BatchReviewItem> values) {
        final long uniqueIds = values.stream().map(item ->
                item.section().id()).distinct().count();
        final long uniqueNames = values.stream().map(item ->
                item.section().name().toLowerCase(java.util.Locale.ROOT))
                .distinct().count();
        if (uniqueIds != values.size() || uniqueNames != values.size()) {
            throw new IllegalArgumentException(
                    "Batch section identifiers and names must be unique");
        }
    }

    private static List<BatchReviewPreset> validatePresets(
            final List<BatchReviewPreset> values) {
        final List<BatchReviewPreset> checked = List.copyOf(
                Objects.requireNonNull(values, "presets"));
        final Set<String> names = new java.util.HashSet<>();
        for (final BatchReviewPreset preset : checked) {
            Objects.requireNonNull(preset, "preset");
            if (!names.add(preset.name().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException(
                        "Batch preset names must be unique");
            }
        }
        return checked;
    }

    private static List<Point2D> checkedMarkerVertices(
            final List<Point2D> sourceVertices,
            final int sourceWidth,
            final int sourceHeight) {
        final List<Point2D> checked = List.copyOf(Objects.requireNonNull(
                sourceVertices, "sourceVertices"));
        if (checked.size() < 3) {
            throw new IllegalArgumentException(
                    "A section marker requires at least three points");
        }
        for (final Point2D point : checked) {
            if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())
                    || point.x() < 0 || point.y() < 0
                    || point.x() > sourceWidth || point.y() > sourceHeight) {
                throw new IllegalArgumentException(
                        "A section marker must stay inside source image bounds");
            }
        }
        double twiceArea = 0;
        for (int index = 0; index < checked.size(); index++) {
            final Point2D point = checked.get(index);
            final Point2D next = checked.get((index + 1) % checked.size());
            twiceArea += point.x() * next.y() - next.x() * point.y();
        }
        if (Math.abs(twiceArea) < 2) {
            throw new IllegalArgumentException(
                    "A section marker must enclose a nonzero source-space area");
        }
        return checked;
    }

    private static String requireText(
            final String value,
            final String name) {
        final String checked = Objects.requireNonNull(value, name).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return checked;
    }
}
