package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import org.atlasalign.application.export.SourcePixelReader;

/** Session queue shared by section windows. Each entry owns a frozen job and read-only source. */
public final class DetectionBatch {
    public static final DetectionBatch SESSION = new DetectionBatch();
    public enum State { QUEUED, WAITING_FOR_SOURCE, RUNNING, PREDICTED, FAILED, CANCELLED }
    public record EntryView(String jobId, String animalId, String sectionId, String preset, State state,
            String output, String message) { }
    private static final class Entry {
        final AnalysisJob job; final DetectionPreset preset; SourcePixelReader source;
        State state = State.QUEUED; String output = "", message = "";
        Entry(AnalysisJob j, DetectionPreset p, SourcePixelReader s) { job = j; preset = p; source = s; }
        EntryView view() { return new EntryView(job.jobId(), job.animalId(), job.sectionId(), preset.name(), state, output, message); }
    }
    public record SavedEntry(AnalysisJob job, DetectionPreset preset, State state, String output, String message) { }
    private final List<Entry> entries = new ArrayList<>();
    private boolean running;
    public synchronized void add(AnalysisJob job, DetectionPreset preset, SourcePixelReader source) {
        if (running) throw new IllegalStateException("Wait for the current batch to finish");
        if (job.regions().isEmpty()) throw new IllegalArgumentException("Select finished ROIs before adding a section");
        for (var e : entries) {
            if (e.state == State.WAITING_FOR_SOURCE && e.job.source().equals(job.source()) && e.job.sectionId().equals(job.sectionId())
                    && e.job.sourceContext().equals(job.sourceContext()) && e.job.regions().equals(job.regions()) && e.job.selection().equals(job.selection())
                    && e.preset.equals(preset)) { e.source = source; e.state = State.QUEUED; e.message = "Input reconnected"; return; }
        }
        if (entries.stream().anyMatch(e -> e.job.source().equals(job.source()) && e.job.sectionId().equals(job.sectionId())
                && e.job.regions().equals(job.regions()) && e.job.selection().equals(job.selection()) && e.state == State.QUEUED))
            throw new IllegalArgumentException("This captured section/input is already queued");
        entries.add(new Entry(job, preset, source));
    }
    public synchronized void retry(int index) {
        if (running) throw new IllegalStateException("Batch is running");
        var e = entries.get(index);
        if (e.state != State.FAILED && e.state != State.CANCELLED) throw new IllegalArgumentException("Select a failed or cancelled entry");
        e.state = e.source == null ? State.WAITING_FOR_SOURCE : State.QUEUED; e.message = "Retry requested";
    }
    public synchronized void save(Path path) throws IOException {
        AnalysisFiles.save(path, "atlasalign-detection-queue-v1", entries.stream().map(e -> new SavedEntry(e.job,e.preset,e.state,e.output,e.message)).toList());
    }
    public synchronized void restore(Path path) throws IOException {
        if (running) throw new IllegalStateException("Batch is running");
        var saved = AnalysisFiles.load(path, "atlasalign-detection-queue-v1", SavedEntry[].class);
        var restored = new ArrayList<Entry>(); final Set<String> ids = new HashSet<>();
        for (var r : saved) {
            if (!ids.add(r.job().jobId())) throw new IOException("Duplicate queued job identity");
            var e = new Entry(r.job(),r.preset(),null);e.output=r.output();e.message=r.message();
            e.state = r.state() == State.PREDICTED ? State.PREDICTED : State.WAITING_FOR_SOURCE;
            if (e.state == State.WAITING_FOR_SOURCE) e.message = "Reopen this section with its input/preset, then Add current section to reconnect";
            restored.add(e);
        }
        entries.clear(); entries.addAll(restored);
    }
    public synchronized void remove(int index) { if (running) throw new IllegalStateException("Batch is running"); entries.remove(index); }
    public synchronized List<EntryView> entries() { return entries.stream().map(Entry::view).toList(); }
    public synchronized boolean running() { return running; }
    public void run(Path folder, BooleanSupplier cancel, BiConsumer<String, Double> progress) throws IOException {
        final List<Entry> work;
        synchronized (this) {
            if (running) throw new IllegalStateException("A batch is already running");
            work = entries.stream().filter(e -> e.state == State.QUEUED).toList();
            if (work.isEmpty()) throw new IllegalArgumentException("Add one or more sections to the queue");
            running = true;
        }
        final Path checkpoint = folder.resolve("batch-" + UUID.randomUUID() + ".queue.json");
        try {
            save(checkpoint);
            for (int i = 0; i < work.size(); i++) {
                final Entry entry = work.get(i); final int index = i;
                if (cancel.getAsBoolean()) break;
                synchronized (this) { entry.state = State.RUNNING; }
                save(checkpoint);
                try {
                    final var result = new DetectionService(entry.source).run(entry.job, entry.preset, folder, false, cancel,
                            (s, p) -> progress.accept("Section " + (index + 1) + "/" + work.size() + " · " + s, (index + p) / work.size()));
                    synchronized (this) { entry.state = State.PREDICTED; entry.output = result.directory().toString(); entry.message = "Review required"; }
                } catch (Exception error) {
                    synchronized (this) { entry.state = cancel.getAsBoolean() ? State.CANCELLED : State.FAILED; entry.message = error.getMessage(); }
                }
                save(checkpoint);
            }
            save(checkpoint);
        } finally { synchronized (this) { running = false; } }
    }
}
