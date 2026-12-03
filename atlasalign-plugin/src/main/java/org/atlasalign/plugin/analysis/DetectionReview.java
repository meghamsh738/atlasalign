package org.atlasalign.plugin.analysis;

import java.util.*;
import java.util.OptionalLong;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;

/** Manual decisions never overwrite automated identities or the exact region masks. */
public final class DetectionReview {
    public enum Decision { UNREVIEWED, ACCEPTED, REJECTED }
    public record ObjectEdit(String id, double x, double y, double z, Decision decision,
            boolean manual, boolean touchesCropBoundary) {
        public ObjectEdit {
            if (Objects.requireNonNull(id).isBlank() || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Object ID and centre must be valid");
            Objects.requireNonNull(decision);
        }
    }
    public record Snapshot(String detectionSha256, List<ObjectEdit> objects, boolean complete, List<String> changes) {
        public Snapshot {
            if (!Objects.requireNonNull(detectionSha256).matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Missing prediction identity");
            objects = List.copyOf(objects); changes = List.copyOf(changes);
            if (objects.stream().map(ObjectEdit::id).distinct().count() != objects.size()) throw new IllegalArgumentException("Duplicate object IDs");
            if (complete && objects.stream().anyMatch(o -> o.decision() == Decision.UNREVIEWED))
                throw new IllegalArgumentException("Unreviewed objects remain");
        }
    }
    private final DetectionService.Result prediction;
    private final String detectionHash;
    private final Map<String, DetectionClassTable.Prediction> classByObject;
    private final Map<String, Long> footprintSamplesByObject;
    private Snapshot current;
    private final Deque<Snapshot> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    public DetectionReview(DetectionService.Result prediction, String hash) {
        this.prediction = prediction; detectionHash = hash;
        try {
            DetectionClassTable.requireMatchingObjectIdentities(
                    prediction.record().classPredictions(), prediction.record().instances());
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException(error.getMessage(), error);
        }
        final Map<String, DetectionClassTable.Prediction> classes = new HashMap<>();
        for (final var row : prediction.record().classPredictions())
            classes.put(Long.toString(row.key().objectId()), row);
        classByObject = Map.copyOf(classes);
        final Map<String, Long> samples = new HashMap<>();
        for (final DetectionService.Instance instance : prediction.record().instances()) {
            samples.put(Long.toString(instance.id()), instance.samples());
        }
        footprintSamplesByObject = Map.copyOf(samples);
        current = new Snapshot(hash, prediction.record().instances().stream().map(o -> new ObjectEdit(Long.toString(o.id()),
                o.x(), o.y(), o.z(), Decision.UNREVIEWED, false, o.touchesCropBoundary())).toList(), false, List.of());
    }
    public Snapshot snapshot() { return current; }
    List<DetectionService.Instance> originalInstances() { return prediction.record().instances(); }
    /** Original ilastik instance footprint in source pixels/voxels; manual dots have no footprint. */
    public OptionalLong originalFootprintSamples(final String objectId) {
        final Long samples = footprintSamplesByObject.get(objectId);
        return samples == null ? OptionalLong.empty() : OptionalLong.of(samples);
    }
    public java.util.Optional<DetectionClassTable.Prediction> classPrediction(String objectId) {
        return java.util.Optional.ofNullable(classByObject.get(objectId));
    }
    public List<String> categories() {
        final var categories = new java.util.TreeSet<String>();
        prediction.record().classPredictions().forEach(row -> {
            categories.add(row.predictedClass()); categories.addAll(row.probabilities().keySet());
        });
        return List.copyOf(categories);
    }

    /** Class labels may propose decisions only for still-unreviewed, non-boundary detections. */
    public int applyClassCategories(java.util.Set<String> selectedCategories) {
        if (!prediction.record().preset().classFilteringEnabled())
            throw new IllegalArgumentException("Enable category filtering with a configured object class table in the model step first");
        final var selected = Objects.requireNonNull(selectedCategories).stream().map(String::strip).filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());
        if (selected.isEmpty()) throw new IllegalArgumentException("Select one or more cell categories before applying the filter");
        final List<ObjectEdit> next = new ArrayList<>(current.objects().size());
        int changed = 0;
        for (final var object : current.objects()) {
            final var row = classByObject.get(object.id());
            if (object.decision() == Decision.UNREVIEWED && !object.manual() && !object.touchesCropBoundary() && row != null) {
                final Decision proposal = selected.contains(row.predictedClass()) ? Decision.ACCEPTED : Decision.REJECTED;
                next.add(new ObjectEdit(object.id(), object.x(), object.y(), object.z(), proposal, false, false));
                changed++;
            } else next.add(object);
        }
        if (changed == 0) throw new IllegalArgumentException("No unreviewed non-boundary objects have a known class prediction; boundary and unknown objects remain unreviewed");
        commit(next, false, "Applied category proposal to " + changed + " unreviewed interior objects; selected=" + String.join(";", selected.stream().sorted().toList()));
        return changed;
    }
    public void restore(Snapshot snapshot) {
        if (!detectionHash.equals(snapshot.detectionSha256())) throw new IllegalArgumentException("Corrections belong to another prediction");
        snapshot.objects().forEach(this::checkBounds);
        final var originalIds = prediction.record().instances().stream().map(o -> Long.toString(o.id())).collect(java.util.stream.Collectors.toSet());
        final var restoredIds = snapshot.objects().stream().filter(o -> !o.manual()).map(ObjectEdit::id).collect(java.util.stream.Collectors.toSet());
        if (!originalIds.equals(restoredIds)) throw new IllegalArgumentException("Automated identities must remain in the review; reject them instead of deleting them");
        current = snapshot; undo.clear(); redo.clear();
    }
    public void decide(String id, Decision decision) {
        replace(id, old -> new ObjectEdit(old.id(), old.x(), old.y(), old.z(), decision, old.manual(), old.touchesCropBoundary()), "Set " + id + " to " + decision);
    }
    public void acceptInterior() {
        commit(current.objects().stream().map(o -> o.decision() == Decision.UNREVIEWED && !o.touchesCropBoundary()
                ? new ObjectEdit(o.id(), o.x(), o.y(), o.z(), Decision.ACCEPTED, o.manual(), false) : o).toList(),
                false, "Accepted all non-boundary detections after visual review");
    }
    public void move(String id, double x, double y, double z) {
        replace(id, old -> new ObjectEdit(old.id(), x, y, z, old.decision(), old.manual(), old.touchesCropBoundary()), "Moved centre " + id);
    }
    public String add(double x, double y, double z) {
        final String id = "manual-" + UUID.randomUUID();
        final var object = new ObjectEdit(id, x, y, z, Decision.ACCEPTED, true, false); checkBounds(object);
        final var next = new ArrayList<>(current.objects()); next.add(object); commit(next, false, "Added " + id); return id;
    }
    public void finish() {
        if (current.objects().stream().anyMatch(o -> o.decision() == Decision.UNREVIEWED))
            throw new IllegalArgumentException("Accept or reject every object, including crop-boundary objects, before finishing review");
        commit(current.objects(), true, "Finished prediction review");
    }
    public void undo() { if (!undo.isEmpty()) { redo.push(current); current = undo.pop(); } }
    public void redo() { if (!redo.isEmpty()) { undo.push(current); current = redo.pop(); } }
    public AnalysisJob measurementJob() {
        if (!current.complete()) throw new IllegalArgumentException("Finish prediction review first");
        if (prediction.record().previewOnly()) throw new IllegalArgumentException("Preview fields cannot supply full-ROI measurements. Run selected ROIs first.");
        final var job = prediction.record().job();
        final boolean identities = prediction.record().preset().objectModel() != null;
        if (!identities && current.objects().stream().anyMatch(ObjectEdit::manual))
            throw new IllegalArgumentException("A signal-only run cannot be converted to complete object counts by adding a few centres");
        return new AnalysisJob(job.schema(), UUID.randomUUID().toString(), job.animalId(), job.sectionId(), job.sourceTitle(),
                job.source(), job.sourceContext(), job.alignmentRevision(), job.roiRevision(), job.alignmentAccepted(),
                job.selection(), job.regions(), identities,
                identities ? current.objects().stream().filter(o -> o.decision() == Decision.ACCEPTED)
                        .map(o -> new ObjectCentre(o.id(), o.x(), o.y(), o.z())).toList() : List.of(),
                "Reviewed ilastik prediction " + prediction.directory() + "; sha256=" + detectionHash
                        + "; pixel_model_sha256=" + prediction.record().preset().pixelModel().sha256()
                        + "; object_model_sha256=" + (prediction.record().preset().objectModel() == null ? "none" : prediction.record().preset().objectModel().sha256())
                        + "; boundary rule: user reviews each boundary object; centre assignment",
                job.zSpacingEvidence(), job.planeContext());
    }
    private void replace(String id, java.util.function.UnaryOperator<ObjectEdit> edit, String action) {
        if (current.objects().stream().noneMatch(o -> o.id().equals(id))) throw new IllegalArgumentException("Select an object");
        final var next = current.objects().stream().map(o -> o.id().equals(id) ? edit.apply(o) : o).toList();
        next.forEach(this::checkBounds); commit(next, false, action);
    }
    private void commit(List<ObjectEdit> objects, boolean complete, String action) {
        final var changes = new ArrayList<>(current.changes()); changes.add(action);
        undo.push(current); redo.clear(); current = new Snapshot(detectionHash, objects, complete, changes);
    }
    private void checkBounds(ObjectEdit o) {
        final var b = prediction.record().bounds(); final var s = prediction.record().job().selection();
        if (o.x() < b.minimumX() || o.x() > b.maximumXExclusive() - 1 || o.y() < b.minimumY()
                || o.y() > b.maximumYExclusive() - 1 || o.z() < s.firstSlice() - 1 || o.z() > s.lastSlice() - 1)
            throw new IllegalArgumentException("Object centre is outside this prediction's source crop/Z range");
    }
}
